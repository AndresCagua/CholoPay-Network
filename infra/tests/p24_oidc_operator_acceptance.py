#!/usr/bin/env python3
"""Real Keycloak PKCE and Network operator-session HTTP acceptance probe."""
import base64
import hashlib
import http.cookiejar
import json
import os
import secrets
import urllib.parse
import urllib.request

from p24_oidc_real_acceptance import LoginForm, NoRedirect, claims, request

ISSUER = os.environ['P24_TEST_ISSUER'].rstrip('/')
NETWORK = os.environ['P24_TEST_NETWORK'].rstrip('/')
ADMIN = os.environ['P24_TEST_ADMIN']
PASSWORD = os.environ['P24_TEST_ADMIN_PASSWORD']
LEGACY = os.environ['P24_TEST_LEGACY_OPERATOR_TOKEN']
REDIRECT = 'http://localhost:3004/oidc/callback'
CLIENT = 'operator-web'


def require(ok, message):
    if not ok:
        raise AssertionError(message)


def login(username, password):
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()), NoRedirect())
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b'=').decode()
    state, nonce = secrets.token_urlsafe(20), secrets.token_urlsafe(20)
    params = {'client_id': CLIENT, 'response_type': 'code', 'scope': 'openid', 'redirect_uri': REDIRECT,
              'state': state, 'nonce': nonce, 'code_challenge': challenge, 'code_challenge_method': 'S256'}
    status, _, page = request(opener, ISSUER + '/protocol/openid-connect/auth?' + urllib.parse.urlencode(params))
    require(status == 200, f'authorization page HTTP {status}')
    form = LoginForm(); form.feed(page.decode())
    require(form.action, 'Keycloak login form missing')
    status, headers, _ = request(opener, form.action, {'username': username, 'password': password, 'credentialId': ''})
    require(status in (302, 303), f'Keycloak login HTTP {status}')
    for _ in range(5):
        callback = urllib.parse.urlsplit(headers['Location'])
        if callback[:3] == urllib.parse.urlsplit(REDIRECT)[:3]:
            break
        require(headers['Location'].startswith(ISSUER + '/'), 'unexpected provider redirect')
        status, headers, _ = request(opener, headers['Location'])
        require(status in (302, 303), f'provider redirect HTTP {status}')
    else:
        raise AssertionError('provider redirect limit exceeded')
    values = urllib.parse.parse_qs(callback.query)
    require(values.get('state') == [state] and 'code' in values, 'OAuth state/code invalid')
    status, _, body = request(opener, ISSUER + '/protocol/openid-connect/token', {
        'grant_type': 'authorization_code', 'client_id': CLIENT, 'redirect_uri': REDIRECT,
        'code': values['code'][0], 'code_verifier': verifier})
    require(status == 200, f'PKCE exchange HTTP {status}')
    tokens = json.loads(body)
    return tokens['access_token'], tokens['id_token']


def session(token):
    return request(urllib.request.build_opener(urllib.request.ProxyHandler({})),
                   NETWORK + '/oidc/v1/operator/session', bearer=token)


def main():
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
    status, _, body = request(opener, ISSUER + '/.well-known/openid-configuration')
    require(status == 200 and json.loads(body)['issuer'] == ISSUER, 'Keycloak discovery/issuer invalid')
    admin_url = ISSUER.replace('/realms/cholopay-local', '/realms/master/protocol/openid-connect/token')
    status, _, body = request(opener, admin_url, {'grant_type': 'password', 'client_id': 'admin-cli', 'username': ADMIN, 'password': PASSWORD})
    require(status == 200, 'Keycloak admin login failed')
    admin_token = json.loads(body)['access_token']
    suffix = secrets.token_hex(6); password = secrets.token_urlsafe(24)
    users = ('operator-' + suffix, 'roleless-' + suffix)
    for username in users:
        payload = {'username': username, 'firstName': 'Operator', 'lastName': 'Acceptance',
                   'email': f'{username}@example.test', 'enabled': True, 'emailVerified': True,
                   'credentials': [{'type': 'password', 'value': password, 'temporary': False}]}
        req = urllib.request.Request(ISSUER.replace('/realms/cholopay-local', '/admin/realms/cholopay-local/users'),
                                     data=json.dumps(payload).encode(), headers={'Authorization': 'Bearer ' + admin_token, 'Content-Type': 'application/json'}, method='POST')
        with opener.open(req, timeout=10) as response:
            require(response.status == 201, 'could not create isolated Keycloak user')
            location = response.headers['Location']
        user_id = location.rstrip('/').split('/')[-1]
        if username == users[0]:
            role_url = ISSUER.replace('/realms/cholopay-local', '/admin/realms/cholopay-local/roles/operator')
            with opener.open(urllib.request.Request(role_url, headers={'Authorization': 'Bearer ' + admin_token}), timeout=10) as response:
                role = json.loads(response.read())
            url = ISSUER.replace('/realms/cholopay-local', '/admin/realms/cholopay-local/users/' + user_id + '/role-mappings/realm')
            req = urllib.request.Request(url, data=json.dumps([role]).encode(), headers={'Authorization': 'Bearer ' + admin_token, 'Content-Type': 'application/json'}, method='POST')
            with opener.open(req, timeout=10) as response:
                require(response.status == 204, 'could not assign synthetic operator realm role')
    valid, id_token = login(users[0], password)
    denied_access, _ = login(users[1], password)
    require(claims(valid).get('token_use') == 'access' and 'operator-api' in claims(valid).get('aud', []), 'operator access token claims missing')
    status, headers, body = session(valid)
    require(status == 200, f'valid role-bearing operator denied: HTTP {status}')
    result = json.loads(body)
    require(result.get('subject') == claims(valid)['sub'] and result.get('roles') == ['operator'], 'operator session identity/role mismatch')
    require(headers.get('Cache-Control', '').lower() == 'no-store', 'operator session is cacheable')
    status, _, _ = session(denied_access)
    require(status == 403, f'roleless access token not denied with 403: HTTP {status}')
    status, _, _ = session(id_token)
    require(status == 401, f'ID token not denied: HTTP {status}')
    wallet, _ = login(users[0], password) if False else (None, None)
    # Obtain a genuine wallet-web access token under the same Keycloak user via the shared helper flow.
    from p24_oidc_real_acceptance import exchange
    exchange(users[0], password)
    # The separate client token is obtained with the same PKCE mechanics, not synthesized.
    wallet = wallet_token(users[0], password)
    status, _, _ = session(wallet)
    require(status == 401, f'wallet access token not denied: HTTP {status}')
    status, _, _ = session(LEGACY)
    require(status == 401, f'legacy operator credential unexpectedly authorized OIDC session: HTTP {status}')
    print('Network operator HTTP acceptance PASS: real operator-web PKCE; assigned role accepted; roleless, ID token, wallet access token and legacy credential denied')


def wallet_token(username, password):
    # Reuse the reference flow with client-specific PKCE redirect and retain the genuine access token.
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()), NoRedirect())
    verifier = secrets.token_urlsafe(48); challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b'=').decode()
    state, nonce = secrets.token_urlsafe(20), secrets.token_urlsafe(20)
    redirect = 'http://localhost:3001/oidc/callback'
    params = {'client_id': 'wallet-web', 'response_type': 'code', 'scope': 'openid', 'redirect_uri': redirect, 'state': state, 'nonce': nonce, 'code_challenge': challenge, 'code_challenge_method': 'S256'}
    status, _, page = request(opener, ISSUER + '/protocol/openid-connect/auth?' + urllib.parse.urlencode(params)); require(status == 200, 'wallet auth page failed')
    form = LoginForm(); form.feed(page.decode()); require(form.action, 'wallet login form missing')
    status, headers, _ = request(opener, form.action, {'username': username, 'password': password, 'credentialId': ''}); require(status in (302, 303), 'wallet login failed')
    for _ in range(5):
        callback = urllib.parse.urlsplit(headers['Location'])
        if callback[:3] == urllib.parse.urlsplit(redirect)[:3]: break
        require(headers['Location'].startswith(ISSUER + '/'), 'unexpected wallet redirect')
        status, headers, _ = request(opener, headers['Location']); require(status in (302, 303), 'wallet provider redirect failed')
    else: raise AssertionError('wallet redirect limit exceeded')
    values = urllib.parse.parse_qs(callback.query); require(values.get('state') == [state] and 'code' in values, 'wallet OAuth state invalid')
    status, _, body = request(opener, ISSUER + '/protocol/openid-connect/token', {'grant_type': 'authorization_code', 'client_id': 'wallet-web', 'redirect_uri': redirect, 'code': values['code'][0], 'code_verifier': verifier})
    require(status == 200, f'wallet PKCE exchange HTTP {status}')
    return json.loads(body)['access_token']


if __name__ == '__main__':
    main()
