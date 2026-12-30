#!/usr/bin/env python3
"""Real Keycloak PKCE -> Costa wallet-account authorization acceptance probe."""
import json
import os
import secrets
import time
import urllib.error
import urllib.parse
import urllib.request

# Reuse the established, real browser-form + PKCE test flow from the existing probe.
from p24_oidc_real_acceptance import create_user, exchange, request, claims

ISSUER = os.environ['P24_TEST_ISSUER'].rstrip('/')
ADMIN = os.environ['P24_TEST_ADMIN']
PASSWORD = os.environ['P24_TEST_ADMIN_PASSWORD']
BANK = os.environ['P24_TEST_BANK'].rstrip('/')
BANK_ADMIN = os.environ['P24_TEST_BANK_ADMIN']


def need(ok, message):
    if not ok:
        raise AssertionError(message)


def access_token(username, password):
    # Repeat the reference helper's Authorization Code + S256 exchange to retain both JWTs.
    import base64, hashlib, html, http.cookiejar
    from html.parser import HTMLParser
    from p24_oidc_real_acceptance import LoginForm, NoRedirect, TOKEN_URL, WEB_REDIRECT
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()), NoRedirect())
    verifier = secrets.token_urlsafe(48)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b'=').decode()
    state, nonce = secrets.token_urlsafe(20), secrets.token_urlsafe(20)
    params = {'client_id':'wallet-web','response_type':'code','scope':'openid','redirect_uri':WEB_REDIRECT,
              'state':state,'nonce':nonce,'code_challenge':challenge,'code_challenge_method':'S256'}
    status, _, page = request(opener, ISSUER+'/protocol/openid-connect/auth?'+urllib.parse.urlencode(params))
    need(status == 200, f'authorization page HTTP {status}')
    form = LoginForm(); form.feed(page.decode()); need(form.action, 'login form missing')
    status, headers, _ = request(opener, form.action, {'username':username,'password':password,'credentialId':''})
    need(status in (302,303), f'login HTTP {status}')
    for _ in range(5):
        callback = urllib.parse.urlsplit(headers['Location'])
        if callback[:3] == urllib.parse.urlsplit(WEB_REDIRECT)[:3]: break
        need(headers['Location'].startswith(ISSUER+'/'), 'unexpected provider redirect')
        status, headers, _ = request(opener, headers['Location']); need(status in (302,303), f'provider redirect HTTP {status}')
    else: raise AssertionError('login redirect limit exceeded')
    values = urllib.parse.parse_qs(callback.query)
    need(values.get('state') == [state], 'OAuth state mismatch')
    status, _, body = request(opener,TOKEN_URL,{'grant_type':'authorization_code','client_id':'wallet-web','redirect_uri':WEB_REDIRECT,'code':values['code'][0],'code_verifier':verifier})
    need(status == 200, f'code exchange HTTP {status}')
    tokens=json.loads(body)
    return tokens['access_token'],tokens['id_token'],tokens['refresh_token']


def main():
    opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    discovery=ISSUER+'/.well-known/openid-configuration'
    for _ in range(120):
        try:
            status,_,body=request(opener,discovery)
            if status==200: break
        except (OSError, urllib.error.URLError):
            pass
        time.sleep(1)
    else: raise RuntimeError('Keycloak discovery unavailable')
    need(json.loads(body)['issuer']==ISSUER,'unexpected issuer')
    master=ISSUER.replace('/realms/cholopay-local','/realms/master/protocol/openid-connect/token')
    status,_,body=request(opener,master,{'grant_type':'password','client_id':'admin-cli','username':ADMIN,'password':PASSWORD})
    need(status==200,'Keycloak admin login failed')
    admin_token=json.loads(body)['access_token']
    suffix=secrets.token_hex(8); password=secrets.token_urlsafe(24)
    users=['accept-a-'+suffix,'accept-b-'+suffix,'accept-unbound-'+suffix]
    for user in users: create_user(opener,admin_token,user,password)
    customers=[]
    for i in range(2):
        req=urllib.request.Request(BANK+'/v1/customers',data=json.dumps({'synthetic_reference':'p24-'+suffix+'-'+str(i)}).encode(),headers={'Authorization':'Bearer '+BANK_ADMIN,'Content-Type':'application/json'},method='POST')
        try:
            with opener.open(req,timeout=20) as response: status,body=response.status,response.read()
        except urllib.error.HTTPError as e: status,body=e.code,e.read()
        need(status==201,f'Costa customer setup HTTP {status}: {body[:200]!r}')
        customers.append(json.loads(body))
    subjects=[]; tokens=[]; refresh_tokens=[]; session_ids=[]
    for i,user in enumerate(users[:2]):
        token,id_token,refresh_token=access_token(user,password); sub=claims(token)['sub']; subjects.append(sub); tokens.append(token); refresh_tokens.append(refresh_token)
        payload={'issuer':ISSUER,'subject':sub,'customer_id':customers[i]['customer_id']}
        req=urllib.request.Request(BANK+'/internal/v1/customer-identity-bindings',data=json.dumps(payload).encode(),headers={'Authorization':'Bearer '+BANK_ADMIN,'Content-Type':'application/json'},method='POST')
        try:
            with opener.open(req,timeout=15) as response: status=response.status
        except urllib.error.HTTPError as e: status=e.code
        need(status==201,f'Costa identity bind HTTP {status}')
        status,_,body=request(opener,BANK+'/v1/wallet/accounts',bearer=token)
        need(status==200,f'bound actor {i+1} account request HTTP {status}')
        accounts=json.loads(body)['accounts']
        expected=[a['account_id'] for a in customers[i]['accounts']]
        need([a['account_id'] for a in accounts]==expected,f'actor {i+1} did not get exactly its own account')
        status,headers,body=request(opener,BANK+'/v1/wallet/session',bearer=token)
        need(status==200,f'bound actor {i+1} session request HTTP {status}')
        need(headers.get('Cache-Control','').lower()=='no-store',f'actor {i+1} session missing no-store')
        session_ids.append(json.loads(body)['session_id'])
    need(subjects[0]!=subjects[1],'distinct users unexpectedly share subject')
    need(session_ids[0]!=session_ids[1],'distinct linked actors share session ID')
    status,_,body=request(opener,ISSUER+'/protocol/openid-connect/token',fields={'grant_type':'refresh_token','client_id':'wallet-web','refresh_token':refresh_tokens[0]})
    need(status==200,'actor A refresh token failed')
    refreshed=json.loads(body)['access_token']
    status,headers,body=request(opener,BANK+'/v1/wallet/session',bearer=refreshed)
    need(status==200 and headers.get('Cache-Control','').lower()=='no-store','refreshed actor A session response invalid')
    need(json.loads(body)['session_id']==session_ids[0],'session ID changed after access-token refresh')
    status,_,body=request(opener,BANK+'/v1/wallet/accounts',bearer=tokens[0])
    need(status==200 and customers[1]['accounts'][0]['account_id'] not in [a['account_id'] for a in json.loads(body)['accounts']],'actor A saw actor B account')
    _,id_token,_=access_token(users[0],password)
    status,_,_=request(opener,BANK+'/v1/wallet/accounts',bearer=id_token)
    need(status==401,f'ID token accepted with HTTP {status}')
    unbound,_,_=access_token(users[2],password)
    status,_,_=request(opener,BANK+'/v1/wallet/accounts',bearer=unbound)
    need(status==401,f'unbound subject accepted with HTTP {status}')
    print('P24 REAL OIDC BANK ACCEPTANCE PASS: Keycloak PKCE; two bound subjects isolated at Costa /v1/wallet/accounts; ID token and unbound subject rejected')

if __name__=='__main__': main()
