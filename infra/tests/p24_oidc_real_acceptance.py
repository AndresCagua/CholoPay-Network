#!/usr/bin/env python3
"""Exercise an isolated Keycloak realm using real authorization-code + PKCE."""
import base64
import hashlib
import html
from html.parser import HTMLParser
import http.cookiejar
import json
import os
import secrets
import time
import urllib.error
import urllib.parse
import urllib.request

ISSUER = os.environ['P24_TEST_ISSUER'].rstrip('/')
ADMIN = os.environ['P24_TEST_ADMIN']
PASSWORD = os.environ['P24_TEST_ADMIN_PASSWORD']
TOKEN_URL = ISSUER + '/protocol/openid-connect/token'
WEB_REDIRECT = 'http://localhost:3001/oidc/callback'
MOBILE_REDIRECT = 'dev.cholopay.wallet:/oauth2redirect'


class LoginForm(HTMLParser):
    def __init__(self):
        super().__init__()
        self.action = None

    def handle_starttag(self, tag, attrs):
        if tag == 'form':
            fields = dict(attrs)
            if fields.get('id') == 'kc-form-login':
                self.action = html.unescape(fields['action'])


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def request(opener, url, fields=None, bearer=None, method=None):
    body = None if fields is None else urllib.parse.urlencode(fields).encode()
    headers = {'Authorization': 'Bearer ' + bearer} if bearer else {}
    req = urllib.request.Request(url, data=body, headers=headers, method=method)
    try:
        with opener.open(req, timeout=10) as response:
            return response.status, dict(response.headers), response.read()
    except urllib.error.HTTPError as error:
        return error.code, dict(error.headers), error.read()


def claims(jwt):
    payload = jwt.split('.')[1]
    return json.loads(base64.urlsafe_b64decode(payload + '=' * (-len(payload) % 4)))


def create_user(opener, admin_token, username, password):
    body = json.dumps({'username': username, 'enabled': True, 'emailVerified': True,
                       'firstName': 'Wallet', 'lastName': 'Test', 'email': username + '@example.invalid',
                       'credentials': [{'type': 'password', 'value': password, 'temporary': False}]}).encode()
    url = ISSUER.replace('/realms/cholopay-local', '/admin/realms/cholopay-local/users')
    req = urllib.request.Request(url, data=body, headers={'Authorization': 'Bearer ' + admin_token,
                                 'Content-Type': 'application/json'}, method='POST')
    with opener.open(req, timeout=10) as response:
        assert response.status == 201, 'could not create isolated test user'


def exchange(username, password, *, client_id='wallet-web', redirect=WEB_REDIRECT, wrong_verifier=False):
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()), NoRedirect())
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b'=').decode()
    state = secrets.token_urlsafe(20)
    nonce = secrets.token_urlsafe(20)
    params = {'client_id': client_id, 'response_type': 'code', 'scope': 'openid', 'redirect_uri': redirect,
              'state': state, 'nonce': nonce, 'code_challenge': challenge, 'code_challenge_method': 'S256'}
    status, _, page = request(opener, ISSUER + '/protocol/openid-connect/auth?' + urllib.parse.urlencode(params))
    assert status == 200, f'authorization page returned {status}'
    form = LoginForm()
    form.feed(page.decode())
    assert form.action, 'login form not found'
    status, headers, _ = request(opener, form.action, {'username': username, 'password': password, 'credentialId': ''})
    assert status in (302, 303), f'login returned {status}'
    for _ in range(5):
        callback = urllib.parse.urlsplit(headers['Location'])
        target = callback._replace(query='', fragment='').geturl()
        # Compare components because urlsplit normalizes some URI scheme spellings.
        if callback[:3] == urllib.parse.urlsplit(redirect)[:3]:
            break
        assert target.startswith(ISSUER + '/'), 'unexpected login redirect destination'
        status, headers, _ = request(opener, headers['Location'])
        assert status in (302, 303), f'intermediate login returned {status} at {callback.path}'
    else:
        raise AssertionError('login redirect limit exceeded')
    values = urllib.parse.parse_qs(callback.query)
    assert values.get('state') == [state] and 'code' in values, 'authorization response invalid'
    status, _, body = request(opener, TOKEN_URL, {'grant_type': 'authorization_code', 'client_id': client_id,
        'redirect_uri': redirect, 'code': values['code'][0], 'code_verifier': secrets.token_urlsafe(48) if wrong_verifier else verifier})
    if wrong_verifier:
        assert status == 400, f'wrong PKCE verifier returned {status}'
        return None
    assert status == 200, f'token exchange returned {status}'
    tokens = json.loads(body)
    access = claims(tokens['access_token'])
    identity = claims(tokens['id_token'])
    assert access['iss'] == ISSUER and identity['iss'] == ISSUER
    assert access['sub'] == identity['sub'] and identity['nonce'] == nonce
    assert 'bank-api' in access['aud'] and access['token_use'] == 'access'
    assert identity.get('token_use') != 'access' and 'bank-api' not in identity['aud']
    status, _, refreshed = request(opener, TOKEN_URL, {'grant_type': 'refresh_token', 'client_id': client_id,
                                                        'refresh_token': tokens['refresh_token']})
    assert status == 200, f'refresh returned {status}'
    next_access = claims(json.loads(refreshed)['access_token'])
    assert next_access['sub'] == access['sub'] and next_access['iss'] == ISSUER
    return access['sub']


def main():
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
    discovery = ISSUER + '/.well-known/openid-configuration'
    for attempt in range(120):
        try:
            status, _, body = request(opener, discovery)
            if status == 200:
                break
        except (OSError, urllib.error.URLError):
            pass
        time.sleep(1)
    else:
        raise RuntimeError('Keycloak discovery did not become available')
    assert json.loads(body)['issuer'] == ISSUER
    master = ISSUER.replace('/realms/cholopay-local', '/realms/master/protocol/openid-connect/token')
    status, _, body = request(opener, master, {'grant_type': 'password', 'client_id': 'admin-cli',
                                               'username': ADMIN, 'password': PASSWORD})
    assert status == 200, f'local provider administration returned {status}'
    admin_token = json.loads(body)['access_token']
    suffix = secrets.token_hex(6)
    password = secrets.token_urlsafe(24)
    users = ['wallet-a-' + suffix, 'wallet-b-' + suffix]
    for username in users:
        create_user(opener, admin_token, username, password)
    first = exchange(users[0], password)
    second = exchange(users[1], password)
    assert first != second, 'test users share a subject'
    exchange(users[0], password, wrong_verifier=True)
    assert exchange(users[0], password, client_id='wallet-mobile', redirect=MOBILE_REDIRECT) == first
    print('Keycloak: discovery, two subjects, web/mobile client PKCE S256, claims, refresh and wrong verifier passed')


if __name__ == '__main__':
    main()
