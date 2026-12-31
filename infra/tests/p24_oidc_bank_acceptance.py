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


def validate_remote_replay(original, replay_status, replay):
    transfer_id = original.get('transfer_id') if isinstance(original, dict) else None
    need(isinstance(transfer_id, str) and bool(transfer_id.strip()), 'remote payment omitted a valid transfer ID')
    need(replay_status in (200, 202) and replay.get('transfer_id') == transfer_id
         and replay.get('state') in ('PENDING', 'COMPLETED'),
         'remote same-key replay changed identity or state')
    return transfer_id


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


def bank_request(opener, path, *, bearer=None, body=None, key=None):
    headers = {'Content-Type': 'application/json'}
    if bearer: headers['Authorization'] = 'Bearer ' + bearer
    if key: headers['Idempotency-Key'] = key
    url = path if path.startswith('http') else (BANK + path)
    req = urllib.request.Request(url, data=None if body is None else json.dumps(body).encode(),
                                 headers=headers, method='GET' if body is None else 'POST')
    try:
        with opener.open(req, timeout=15) as response: return response.status, json.loads(response.read())
    except urllib.error.HTTPError as error:
        raw = error.read()
        try: value = json.loads(raw)
        except ValueError: value = raw.decode(errors='replace')
        return error.code, value


def account_balance(opener, bank, account_id, bearer):
    status, value = bank_request(opener, f'{bank}/v1/accounts/{account_id}/balance', bearer=bearer)
    if status == 404:
        status, value = bank_request(opener, f'{bank}/v1/wallet/accounts', bearer=bearer)
        need(status == 200, f'wallet account balance read failed: HTTP {status} {value}')
        account = next((item for item in value.get('accounts', []) if item.get('account_id') == account_id), None)
        need(account is not None, f'wallet account balance omitted {account_id}: {value}')
        return account.get('balance_minor')
    need(status == 200, f'account balance read failed: HTTP {status} {value}')
    return value.get('balance_minor')


def provision_settlement_participant(opener, participant_id, name, operator_token):
    status, value = bank_request(
        opener, 'http://network:8080/internal/v1/operator/settlement-accounts',
        bearer=operator_token,
        body={'participant_id':participant_id, 'opening_balance_minor':100000, 'currency':'USD',
              'reason':'isolated P24 QR settlement float'},
        key='p24-qr-settlement-account-' + name.lower(),
    )
    need(status in (200, 201) and value.get('participant_id') == participant_id
         and value.get('currency') == 'USD' and value.get('balance_minor') == 100000,
         f'{name} settlement account provisioning failed: HTTP {status} {value}')
    print(f'P24 {name} isolated settlement float provisioned')


def main():
    import sys
    if '--verify-replay-fixture' in sys.argv:
        original={'transfer_id':'transfer-fixture'}
        for state in ('PENDING','COMPLETED'):
            if validate_remote_replay(original,202,{'transfer_id':'transfer-fixture','state':state}) != 'transfer-fixture':
                raise AssertionError('same-transfer replay fixture did not preserve transfer identity')
        for invalid in ({}, {'transfer_id':None}, {'transfer_id':'   '}):
            try: validate_remote_replay(invalid,202,{'transfer_id':'transfer-fixture','state':'PENDING'})
            except AssertionError: pass
            else: raise AssertionError('invalid original transfer ID was accepted')
        try: validate_remote_replay(original,202,{'transfer_id':'other-transfer','state':'PENDING'})
        except AssertionError: pass
        else: raise AssertionError('replay with changed transfer identity was accepted')
        print('REMOTE REPLAY UNIT PASS: pending/completed allowed, original ID required, identity stable')
        return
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

    # Disposable owner provisions a real local CholoKey QR; the OIDC payer funds and pays it.
    network_id = '00000000-0000-4000-8000-000000000201'
    participant_id = '00000000-0000-4000-8000-000000000101'
    operator_token = os.environ['P24_TEST_OPERATOR_TOKEN']
    for path, payload in (
        ('networks', {'network_id': network_id, 'code': 'RED_COSTA', 'kind': 'BANKING'}),
        ('participants', {'participant_id': participant_id, 'network_id': network_id, 'code': 'BANCO_COSTA'}),
    ):
        req = urllib.request.Request(
            f'http://network:8080/internal/v1/operator/{path}',
            data=json.dumps(payload).encode(),
            headers={'Authorization': 'Bearer ' + operator_token, 'Content-Type': 'application/json'},
            method='POST',
        )
        try:
            with opener.open(req, timeout=15) as response:
                status = response.status
        except urllib.error.HTTPError as error:
            status = error.code
        need(status == 201, f'Network {path} registration HTTP {status}')
    # Register Sierra alongside Costa using the same isolated network/operator fixture.
    sierra_participant_id = '00000000-0000-4000-8000-000000000102'
    req = urllib.request.Request(
        'http://network:8080/internal/v1/operator/participants',
        data=json.dumps({'participant_id': sierra_participant_id, 'network_id': network_id, 'code': 'BANCO_SIERRA'}).encode(),
        headers={'Authorization': 'Bearer ' + operator_token, 'Content-Type': 'application/json'}, method='POST')
    try:
        with opener.open(req, timeout=15) as response: status = response.status
    except urllib.error.HTTPError as error: status = error.code
    need(status == 201, f'Network Sierra participant registration HTTP {status}')
    sierra = os.environ['P24_TEST_SIERRA'].rstrip('/')
    sierra_admin = os.environ['P24_TEST_SIERRA_ADMIN']
    provision_settlement_participant(opener, '00000000-0000-4000-8000-000000000101', 'Costa', operator_token)
    provision_settlement_participant(opener, '00000000-0000-4000-8000-000000000102', 'Sierra', operator_token)
    req = urllib.request.Request(sierra + '/v1/customers', data=json.dumps({'synthetic_reference':'p24-sierra-owner-'+suffix}).encode(),
                                 headers={'Authorization':'Bearer '+sierra_admin,'Content-Type':'application/json'}, method='POST')
    with opener.open(req, timeout=15) as response: sierra_owner = json.loads(response.read())
    sierra_account = sierra_owner['accounts'][0]['account_id']
    sierra_owner_token = sierra_owner['access_token']

    owner_ref='p24-qr-owner-'+suffix
    req=urllib.request.Request(BANK+'/v1/customers',data=json.dumps({'synthetic_reference':owner_ref}).encode(),headers={'Authorization':'Bearer '+BANK_ADMIN,'Content-Type':'application/json'},method='POST')
    with opener.open(req,timeout=15) as response: owner=json.loads(response.read())
    owner_account=owner['accounts'][0]['account_id']
    owner_token=owner['access_token']
    source_account=customers[0]['accounts'][0]['account_id']
    fund_key='p24-fund-'+suffix
    status,funded=bank_request(opener,'/internal/v1/sandbox/funding',bearer=BANK_ADMIN,body={'account_id':source_account,'amount_minor':1000},key=fund_key)
    need(status==201 and funded.get('state')=='APPLIED',f'sandbox funding failed: HTTP {status} {funded}')
    status,created=bank_request(opener,'/v1/keys',bearer=owner_token,body={'accountId':owner_account,'keyType':'RANDOM','keyValue':'p24-'+suffix,'accountKind':'PERSONAL'},key='p24-key-'+suffix)
    need(status==201,f'owner key provisioning failed: HTTP {status} {created}')
    key_id=created.get('keyId') or created.get('key_id')
    need(key_id,'key provisioning response omitted key ID')
    status,qr=bank_request(opener,f'/v1/keys/{key_id}/qr',bearer=owner_token)
    need(status==200 and qr.get('payload'),f'static QR provisioning failed: HTTP {status} {qr}')
    payload=qr['payload']
    status,preview=bank_request(opener,'/v1/wallet/qr/payment-previews',bearer=tokens[0],body={'payload':payload})
    need(status==200,f'OIDC QR preview failed: HTTP {status} {preview}')
    need(preview.get('currency')=='USD',f'preview did not verify same-bank USD recipient: {preview}')
    payment_key='p24-qr-payment-'+suffix
    payment_body={'source_account_id':source_account,'payload':payload,'amount_minor':250}
    status,paid=bank_request(opener,'/v1/wallet/qr/payments',bearer=tokens[0],body=payment_body,key=payment_key)
    need(status==200 and paid.get('state')=='COMPLETED',f'OIDC same-bank QR payment failed: HTTP {status} {paid}')
    replay_status,replay=bank_request(opener,'/v1/wallet/qr/payments',bearer=refreshed,body=payment_body,key=payment_key)
    need(replay_status==200 and replay.get('transfer_id')==paid.get('transfer_id') and replay.get('journal_id')==paid.get('journal_id'),f'same-key replay differed: HTTP {replay_status} {replay}')
    status,_,accounts_body=request(opener,BANK+'/v1/wallet/accounts',bearer=tokens[0])
    need(status==200,f'post-payment account read failed: HTTP {status}')
    payer_after=next((a for a in json.loads(accounts_body)['accounts'] if a['account_id']==source_account),None)
    need(payer_after is not None and payer_after.get('balance_minor')==750,f'payer balance was not debited exactly once: {payer_after}')
    status,owner_after=bank_request(opener,f'/v1/accounts/{owner_account}/balance',bearer=owner_token)
    need(status==200 and owner_after.get('balance_minor')==250,'owner balance was not credited exactly once')
    need(paid.get('amount_minor')==250,'payment amount mismatch')

    # Cross-bank preview is OIDC-authenticated at Costa but resolved by Sierra's real owner route.
    sierra_key_value = 'p24-sierra-' + suffix
    status, sierra_key = bank_request(opener, sierra + '/v1/keys', bearer=sierra_owner_token,
        body={'accountId':sierra_account,'keyType':'RANDOM','keyValue':sierra_key_value,'accountKind':'PERSONAL'},
        key='p24-sierra-key-'+suffix)
    need(status == 201, f'Sierra owner key provisioning failed: HTTP {status} {sierra_key}')
    sierra_key_id = sierra_key.get('keyId') or sierra_key.get('key_id')
    need(sierra_key_id, f'Sierra key response omitted key ID: {sierra_key}')
    status, sierra_qr = bank_request(opener, f'{sierra}/v1/keys/{sierra_key_id}/qr', bearer=sierra_owner_token)
    need(status == 200 and sierra_qr.get('payload'), f'Sierra QR provisioning failed: HTTP {status} {sierra_qr}')
    remote_payload = sierra_qr['payload']
    payer_before_preview = account_balance(opener, BANK, source_account, tokens[0])
    receiver_before_preview = account_balance(opener, sierra, sierra_account, sierra_owner_token)
    need(payer_before_preview == 750 and receiver_before_preview == 0,
         f'remote pre-preview balances unexpected: payer={payer_before_preview} receiver={receiver_before_preview}')
    status, remote_preview = bank_request(opener, '/v1/wallet/qr/payment-previews', bearer=tokens[0], body={'payload':remote_payload})
    need(status == 200, f'OIDC remote Sierra QR preview failed: HTTP {status} {remote_preview}')
    need(remote_preview.get('currency') == 'USD', f'remote preview currency mismatch: {remote_preview}')
    need(account_balance(opener, BANK, source_account, tokens[0]) == payer_before_preview
         and account_balance(opener, sierra, sierra_account, sierra_owner_token) == receiver_before_preview,
         'remote QR preview changed payer or receiver balance')
    remote_payment_key = 'p24-qr-sierra-payment-' + suffix
    remote_payment_body = {'source_account_id':source_account,'payload':remote_payload,'amount_minor':250}
    remote_status, remote_paid = bank_request(opener, '/v1/wallet/qr/payments', bearer=tokens[0], body=remote_payment_body, key=remote_payment_key)
    need(remote_status in (200, 202), f'OIDC remote Sierra payment not accepted: HTTP {remote_status} {remote_paid}')
    need(remote_paid.get('state') == 'PENDING', f'remote payment should be truthfully nonterminal PENDING: {remote_paid}')
    remote_replay_status, remote_replay = bank_request(opener, '/v1/wallet/qr/payments', bearer=refreshed,
        body=remote_payment_body, key=remote_payment_key)
    transfer_id = validate_remote_replay(remote_paid, remote_replay_status, remote_replay)
    deadline = time.monotonic() + 60
    terminal = None
    while time.monotonic() < deadline:
        transfer_status, transfer = bank_request(opener, f'http://network:8080/internal/v1/transfers/{transfer_id}')
        if transfer_status == 200 and transfer.get('state', transfer.get('State')) == 'COMPLETED':
            terminal = transfer
            break
        time.sleep(0.25)
    need(terminal is not None, f'remote settlement did not complete within 60s: last transfer={transfer if "transfer" in locals() else None}')
    evidence_status, evidence = bank_request(opener, f'http://network:8080/internal/v1/settlements/{transfer_id}/evidence',
        bearer=os.environ['P24_TEST_COSTA_QR_TOKEN'])
    need(evidence_status == 200 and evidence.get('state') == 'SETTLED_JOURNAL_COMMITTED'
         and len(evidence.get('evidence_hash', '')) == 64,
         f'machine settlement evidence missing: HTTP {evidence_status} {evidence}')
    final_status, final_replay = bank_request(opener, '/v1/wallet/qr/payments', bearer=refreshed,
        body=remote_payment_body, key=remote_payment_key)
    need(final_status in (200, 202) and final_replay.get('transfer_id') == transfer_id
         and final_replay.get('state') == 'COMPLETED',
         f'post-settlement same-key replay changed transfer/state: HTTP {final_status} {final_replay}')
    payer_final = account_balance(opener, BANK, source_account, tokens[0])
    receiver_final = account_balance(opener, sierra, sierra_account, sierra_owner_token)
    need(payer_final == 500 and receiver_final == 250,
         f'remote settlement balances were not applied exactly once: payer={payer_final} receiver={receiver_final}')
    print(f'P24 OIDC remote Sierra QR settlement PASS: transfer={transfer_id}; evidence={evidence.get("state")}; payer=500 receiver=250 after one 250 payment and same-key replay')
    _,id_token,_=access_token(users[0],password)
    status,_,_=request(opener,BANK+'/v1/wallet/accounts',bearer=id_token)
    need(status==401,f'ID token accepted with HTTP {status}')
    unbound,_,_=access_token(users[2],password)
    status,_,_=request(opener,BANK+'/v1/wallet/accounts',bearer=unbound)
    need(status==401,f'unbound subject accepted with HTTP {status}')
    print('P24 REAL OIDC BANK ACCEPTANCE PASS: Keycloak PKCE; two bound subjects isolated at Costa /v1/wallet/accounts; ID token and unbound subject rejected; local QR preview, payment, refreshed replay and balances verified')

if __name__=='__main__': main()
