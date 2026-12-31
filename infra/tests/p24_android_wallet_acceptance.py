#!/usr/bin/env python3
"""Provision synthetic Costa identity, then prove Android AppAuth callback and own-account UI."""
from __future__ import annotations
import json, os, re, secrets, subprocess, sys, time, urllib.error, urllib.parse, urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta, timezone
from pathlib import Path

ISSUER=os.environ['P24_TEST_ISSUER'].rstrip('/')
KC_CONTAINER=os.environ['P24_TEST_KEYCLOAK_CONTAINER']
BANK=os.environ['P24_TEST_BANK'].rstrip('/')
ADMIN=os.environ['P24_TEST_ADMIN']; ADMIN_PASSWORD=os.environ['P24_TEST_ADMIN_PASSWORD']
BANK_ADMIN=os.environ['P24_TEST_BANK_ADMIN']; ADB=os.environ['P24_TEST_ADB']; SERIAL=os.environ['P24_TEST_SERIAL']
ADB_PORT=os.environ['P24_TEST_ADB_SERVER_PORT']
EVIDENCE=Path(os.environ['P24_TEST_EVIDENCE'])
UI_SNAPSHOT=EVIDENCE.parent/'ui-hierarchy.xml'

def fail(message): raise RuntimeError(message)
def redact_debug_text(value, secret_values=()):
    for secret in secret_values:
        if secret: value=value.replace(secret,'<redacted>')
    value=re.sub(r'(?i)([?&](?:code|state|session_state|access_token|refresh_token|id_token|error_description)=)[^&\s]+',r'\1<redacted>',value)
    value=re.sub(r'(?i)(bearer\s+)[^\s,;]+',r'\1<redacted>',value)
    value=re.sub(r'(?i)((?:access[_ -]?token|refresh[_ -]?token|password|secret|account[_ -]?id|session[_ -]?id)[\w-]*\s*[=: ]\s*)[^\s,;]+',r'\1<redacted>',value)
    return re.sub(r'\b[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\b','<redacted-jwt>',value)
def call(url, data=None, headers=None, method=None):
    req=urllib.request.Request(url,data=data,headers=headers or {},method=method)
    try:
        with urllib.request.urlopen(req,timeout=12) as r: return r.status,dict(r.headers),r.read()
    except urllib.error.HTTPError as e: return e.code,dict(e.headers),e.read()
def post_json(url,obj,bearer=None):
    h={'Content-Type':'application/json'}
    if bearer: h['Authorization']='Bearer '+bearer
    return call(url,json.dumps(obj).encode(),h,'POST')
def synthetic_login_credentials():
    suffix=secrets.token_hex(5)
    return suffix,'androidwallet'+suffix,secrets.token_hex(18)
def bank_fixture_request(path, *, bearer, expected, body=None, key=None):
    headers={'Authorization':'Bearer '+bearer}
    if key:headers['Idempotency-Key']=key
    if body is not None:headers['Content-Type']='application/json'
    status,_,raw=call(BANK+path,json.dumps(body).encode() if body is not None else None,headers)
    if status!=expected:fail(f'Android QR fixture request returned HTTP {status}, expected {expected}')
    return json.loads(raw)
def prepare_local_qr(suffix,payer_account):
    owner=bank_fixture_request('/v1/customers',bearer=BANK_ADMIN,expected=201,
        body={'synthetic_reference':'p24-android-owner-'+suffix})
    owner_account=owner['accounts'][0]['account_id'];owner_token=owner['access_token']
    REDACT_VALUES.extend((owner_token,owner_account,payer_account))
    funded=bank_fixture_request('/internal/v1/sandbox/funding',bearer=BANK_ADMIN,expected=201,
        body={'account_id':payer_account,'amount_minor':1000},key='fund-'+suffix)
    if funded.get('state')!='APPLIED':fail('Android QR sandbox funding was not applied')
    key=bank_fixture_request('/v1/keys',bearer=owner_token,expected=201,key='key-'+suffix,
        body={'accountId':owner_account,'keyType':'RANDOM','keyValue':'p24-android-'+suffix,'accountKind':'PERSONAL'})
    key_id=key.get('keyId') or key.get('key_id')
    if not key_id:fail('Android QR fixture did not receive a key ID')
    qr=bank_fixture_request(f'/v1/keys/{key_id}/qr/dynamic',bearer=owner_token,expected=201,
        body={'amountMinor':250,'reference':'Android acceptance','expiresAt':(datetime.now(timezone.utc)+timedelta(minutes=20)).isoformat()})
    payload=qr.get('payload','')
    if qr.get('environment')!='synthetic' or not re.fullmatch(r'cholokey\.qr\.v1\.[A-Za-z0-9_-]+',payload):
        fail('Android QR fixture did not receive a shell-safe synthetic payload')
    REDACT_VALUES.append(payload)
    return {'qr_payload':payload,'owner_account':owner_account,'owner_token':owner_token}
def create_keycloak_user(admin,username):
    admin('create','users','-r','cholopay-local','-s','username='+username,
          '-s','enabled=true','-s','emailVerified=true','-s','email='+username+'@example.invalid',
          '-s','firstName=Wallet','-s','lastName=Acceptance')
def run_admin_command(args, runner=None):
    try:
        return (runner or subprocess.run)(['docker','exec',KC_CONTAINER,'/opt/keycloak/bin/kcadm.sh',*args],
                      capture_output=True,text=True,timeout=20)
    except subprocess.TimeoutExpired:
        fail(f'isolated Keycloak admin command timed out at {args[0]}')

def setup():
    suffix,username,password=synthetic_login_credentials()
    REDACT_VALUES.extend((username,password,ADMIN_PASSWORD,BANK_ADMIN))
    def kcadm(*args):
        result=run_admin_command(args)
        if result.returncode:
            detail=' '.join(redact_debug_text(result.stderr,REDACT_VALUES).split())[:250]
            fail('isolated Keycloak admin command failed: '+detail)
        return result.stdout
    kcadm('config','credentials','--server','http://localhost:8080','--realm','master',
          '--user',ADMIN,'--password',ADMIN_PASSWORD)
    kcadm('update','events/config','-r','cholopay-local','-s','eventsEnabled=true',
          '-s','eventsExpiration=600','-s','enabledEventTypes=["LOGIN","LOGIN_ERROR","CODE_TO_TOKEN","CODE_TO_TOKEN_ERROR"]')
    event_config=json.loads(kcadm('get','events/config','-r','cholopay-local'))
    expected_events={'LOGIN','LOGIN_ERROR','CODE_TO_TOKEN','CODE_TO_TOKEN_ERROR'}
    if event_config.get('eventsEnabled') is not True or not expected_events.issubset(set(event_config.get('enabledEventTypes') or [])):
        fail('isolated Keycloak user-event storage did not enable required event types')
    def bind_identity(suffix,username,password):
        REDACT_VALUES.extend((username,password))
        create_keycloak_user(kcadm,username)
        matches=json.loads(kcadm('get','users','-r','cholopay-local','-q','username='+username))
        subjects=[entry['id'] for entry in matches if entry.get('username')==username and entry.get('id')]
        if len(subjects)!=1:fail('Keycloak admin API did not uniquely identify the created user')
        kcadm('set-password','-r','cholopay-local','--username',username,'--new-password',password)
        status,_,raw=post_json(BANK+'/v1/customers',{'synthetic_reference':'p24-android-'+suffix},BANK_ADMIN)
        if status!=201:fail(f'Costa synthetic customer creation HTTP {status}')
        customer=json.loads(raw); accounts=customer.get('accounts',[])
        if len(accounts)!=1:fail('Costa synthetic customer must have exactly one account')
        status,_,_=post_json(BANK+'/internal/v1/customer-identity-bindings',
            {'issuer':ISSUER,'subject':subjects[0],'customer_id':customer['customer_id']},BANK_ADMIN)
        if status!=201:fail(f'Costa identity binding HTTP {status}')
        account=accounts[0]
        return {'username':username,'password':password,'account_suffix':account['account_id'][-4:],
                'currency':account['currency']}, account, customer
    evidence,account,customer=bind_identity(suffix,username,password)
    if os.environ.get('P24_ANDROID_LOCAL_QR')=='1':
        evidence.update(prepare_local_qr(suffix,account['account_id']))
        evidence.update(payer_account=account['account_id'],payer_token=customer['access_token'])
    if os.environ.get('P24_ANDROID_QR_FAULT_STATUS'):
        other,_,_=bind_identity(*synthetic_login_credentials())
        if other['account_suffix']==evidence['account_suffix']:
            fail('Synthetic account display suffixes must be distinct for the isolation check')
        evidence['other_identity']=other
    EVIDENCE.write_text(json.dumps(evidence))
    print('SYNTHETIC_FIXTURE: isolated Keycloak identities bound to generated Costa accounts')
REDACT_VALUES=[]
def adb(*args,timeout=15):
    try:
        result=subprocess.run([ADB,'-P',ADB_PORT,'-s',SERIAL,*args],capture_output=True,text=True,timeout=timeout)
    except subprocess.TimeoutExpired:
        fail(f'isolate ADB command timed out at {args[0]}')
    if result.returncode:
        detail=' '.join(redact_debug_text(result.stderr.replace('\\x1b',''),REDACT_VALUES).split())[:240]
        fail(f'isolate ADB command failed ({result.returncode}) at {args[0]}: {detail}')
    return result.stdout
def normalized(value):
    return ' '.join((value or '').split()).casefold()
def is_sign_in_action(attrs):
    label=normalized(attrs.get('text'))+' '+normalized(attrs.get('content-desc'))
    return ('iniciar sesión' in label and attrs.get('clickable')=='true'
            and attrs.get('enabled','true')!='false')
def is_chrome_skip_action(attrs):
    label=normalized(attrs.get('text'))+' '+normalized(attrs.get('content-desc'))
    phrases=('use without an account','usar sin una cuenta')
    return any(phrase in label for phrase in phrases) and attrs.get('clickable')=='true' and attrs.get('enabled','true')!='false'
def is_keycloak_submit_action(attrs):
    return ('kc-login' in attrs.get('resource-id','').lower()
            and attrs.get('clickable')=='true'
            and attrs.get('enabled','true')!='false'
            and attrs.get('visible-to-user','true')!='false')
def is_keycloak_input_action(attrs,field):
    resource_id=attrs.get('resource-id','').lower()
    class_name=attrs.get('class','').lower()
    return (field.lower() in resource_id
            and any(kind in class_name for kind in ('edittext','autocomplete'))
            and attrs.get('enabled','true')!='false'
            and attrs.get('visible-to-user','true')!='false'
            and (attrs.get('clickable')=='true' or attrs.get('focusable')=='true'))
def is_chrome_first_run(xml):
    content=normalized(xml)
    return 'make chrome your own' in content and ('use without an account' in content or 'add account to device' in content)
def sanitized_ui(xml):
    root=ET.fromstring(xml)
    secrets_to_redact=[]
    if EVIDENCE.exists():
        try:
            data=json.loads(EVIDENCE.read_text())
            secrets_to_redact=[data.get('username',''),data.get('password','')]
        except (ValueError,OSError):
            pass
    import re
    allowed={'text','content-desc','resource-id','class','bounds','clickable','enabled','visible-to-user'}
    for node in root.iter('node'):
        clean={key:value for key,value in node.attrib.items() if key in allowed}
        for key,value in tuple(clean.items()):
            clean[key]=redact_debug_text(value,secrets_to_redact)
        node.attrib.clear();node.attrib.update(clean)
    return ET.tostring(root,encoding='unicode')
def ui():
    adb('shell','uiautomator','dump','/sdcard/p24-window.xml',timeout=20)
    xml=adb('exec-out','cat','/sdcard/p24-window.xml')
    if not UI_SNAPSHOT.exists() and ('Iniciar sesión' in xml or 'Paga con QR' in xml):
        UI_SNAPSHOT.write_text(sanitized_ui(xml))
    return xml
def nodes(xml):
    try:return list(ET.fromstring(xml).iter('node'))
    except ET.ParseError:return []
def locate(xml,predicate,what):
    import re
    for n in nodes(xml):
        if predicate(n.attrib):
            nums=list(map(int,re.findall(r'\d+',n.attrib.get('bounds',''))))
            if len(nums)==4:return (nums[0]+nums[2])//2,(nums[1]+nums[3])//2
    fail('Android UI element absent: '+what)
def redacted_visible_text(xml, secret_values=()):
    visible=' | '.join(n.attrib.get('text','') for n in nodes(xml) if n.attrib.get('text'))
    return redact_debug_text(visible,secret_values)[:350]
def summarize_active_activity(dumpsys):
    lines=dumpsys.splitlines()
    for marker in ('topResumedActivity','mResumedActivity','mFocusedActivity'):
        for line in lines:
            if marker not in line: continue
            tokens=line.split()
            for index,token in enumerate(tokens[:-1]):
                if not token.startswith('u') or not token[1:].isdigit(): continue
                component=tokens[index+1].strip(',;{}')
                if '/' not in component: continue
                package,activity=component.split('/',1)
                if package and activity and all(c.isalnum() or c in '._$' for c in package+activity):
                    return package+'/'+activity
    return 'unknown'
def summarize_keycloak_input_state(xml,username,password):
    form_nodes=nodes(xml)
    username_values=[n.attrib.get('text','') for n in form_nodes if is_keycloak_input_action(n.attrib,'username')]
    password_values=[n.attrib.get('text','') for n in form_nodes if is_keycloak_input_action(n.attrib,'password')]
    masks=set('•●*·')
    placeholders={'username','user name','email','password','username or email','email or username','enter username','enter your username','enter password','enter your password'}
    def state(values,expected,masked=False,hidden=False):
        values=[value for value in values if normalized(value) not in placeholders]
        if expected in values:return 'match'
        if masked and any(len(value)==len(expected) and value and all(char in masks for char in value) for value in values):
            return 'masked-length-match'
        if hidden:return 'unavailable'
        return 'mismatch' if any(values) else 'unavailable'
    return f'username={state(username_values,username)};password={state(password_values,password,masked=True,hidden=True)}'
def summarize_keycloak_input_nodes(xml):
    items=[]
    for label,marker in (('username','username'),('password','password'),('submit','kc-login')):
        matched=[n for n in nodes(xml) if marker in n.attrib.get('resource-id','').lower()]
        summaries=[]
        for node in matched[:5]:
            class_name=node.attrib.get('class','unknown')
            if not re.fullmatch(r'[A-Za-z0-9._$]+',class_name):class_name='unknown'
            flags=''.join(code for key,code in (('clickable','C'),('focusable','F'),('enabled','E'),('visible-to-user','V')) if node.attrib.get(key)=='true') or '-'
            summaries.append(class_name+':'+flags)
        items.append(f'{label}={len(matched)}[{",".join(summaries)}]')
    return ';'.join(items)
def summarize_login_events(raw):
    try: events=json.loads(raw)
    except (TypeError,ValueError): return 'unavailable'
    if not isinstance(events,list): return 'unavailable'
    allowed={'LOGIN','LOGIN_ERROR','CODE_TO_TOKEN','CODE_TO_TOKEN_ERROR'}
    relevant=[event for event in events if isinstance(event,dict) and event.get('type') in allowed]
    all_types=','.join(event['type'] for event in relevant[:5]) or 'none'
    wallet_types=','.join(event['type'] for event in relevant if event.get('clientId')=='wallet-mobile') or 'none'
    unmatched=sum(1 for event in relevant if event.get('clientId')!='wallet-mobile')
    return f'all={all_types};wallet={wallet_types};unmatched={unmatched}'
def query_login_events():
    try:
        result=subprocess.run(['docker','exec',KC_CONTAINER,'/opt/keycloak/bin/kcadm.sh',
            'get','events','-r','cholopay-local','--offset','0','--limit','20'],
            capture_output=True,text=True,timeout=20)
    except (OSError,subprocess.TimeoutExpired): return 'unavailable'
    if result.returncode: return 'unavailable'
    return summarize_login_events(result.stdout)
def summarize_keycloak_http(raw):
    prefix='/realms/cholopay-local'
    routes={('GET',prefix+'/.well-known/openid-configuration'):'discovery',
            ('GET',prefix+'/protocol/openid-connect/auth'):'authorization',
            ('POST',prefix+'/login-actions/authenticate'):'form_post',
            ('GET',prefix+'/login-actions/required-action'):'required_action',
            ('POST',prefix+'/login-actions/required-action'):'required_action',
            ('POST',prefix+'/protocol/openid-connect/token'):'token_post'}
    statuses={route:set() for route in routes.values()}
    for line in raw.splitlines():
        fields=line.split()
        if len(fields)<4 or fields[-4]!='P24_HTTP':continue
        method,path,status=fields[-3:]
        route=routes.get((method,path.split('?',1)[0]))
        if route and re.fullmatch(r'[1-5][0-9]{2}',status):statuses[route].add(status)
    if not statuses['discovery']:return 'unavailable'
    return ';'.join(name+'='+(','.join(sorted(codes)) or 'none') for name,codes in statuses.items())
def query_keycloak_http():
    try:
        result=subprocess.run(['docker','logs',KC_CONTAINER],capture_output=True,text=True,timeout=20)
    except (OSError,subprocess.TimeoutExpired):return 'unavailable'
    if result.returncode:return 'unavailable'
    return summarize_keycloak_http(result.stdout+'\n'+result.stderr)
def wait(predicate,what,seconds=60,*,include_visible_text=True):
    end=time.monotonic()+seconds; latest=''
    while time.monotonic()<end:
        latest=ui()
        if predicate(latest):return latest
        time.sleep(1)
    visible=redacted_visible_text(latest,REDACT_VALUES) if include_visible_text else '[omitted]'
    try: active=summarize_active_activity(adb('shell','dumpsys','activity','activities'))
    except Exception: active='unavailable'
    print(f'ANDROID_ACTIVE_ACTIVITY={active}',file=sys.stderr)
    try: login_events=query_login_events()
    except Exception: login_events='unavailable'
    print(f'ANDROID_KEYCLOAK_LOGIN_EVENTS={login_events}',file=sys.stderr)
    print(f'ANDROID_KEYCLOAK_HTTP={query_keycloak_http()}',file=sys.stderr)
    fail(f'timeout waiting for {what}; visible text: {visible}')
def tap(p):adb('shell','input','tap',str(p[0]),str(p[1]))
def enter_keycloak_credentials(screen,username,password):
    tap(locate(screen,lambda attrs:is_keycloak_input_action(attrs,'username'),'Keycloak username input'))
    for field,value in (('username',username),('password',password)):
        wait(lambda xml:any(is_keycloak_input_action(n.attrib,field) and n.attrib.get('focused')=='true' for n in nodes(xml)),
             f'Keycloak {field} focus',10,include_visible_text=False)
        adb('shell','input','text',value)
        if field=='username':adb('shell','input','keyevent','KEYCODE_TAB')
def submit_keycloak_form(screen):
    for step in range(5):
        if any(is_keycloak_submit_action(n.attrib) and n.attrib.get('focused')=='true' for n in nodes(screen)):
            adb('shell','input','keyevent','KEYCODE_SPACE')
            return
        if step<4:
            adb('shell','input','keyevent','KEYCODE_TAB')
            screen=ui()
    fail('Keycloak sign-in button did not receive keyboard focus')
def find_wallet_node(label, *, resource_id=False):
    def matches(attrs):
        if resource_id:
            return attrs.get('resource-id','').rsplit('/',1)[-1]==label
        return any(normalized(label) in normalized(attrs.get(key)) for key in ('text','content-desc'))
    for step in range(9):
        screen=ui()
        if any(matches(node.attrib) for node in nodes(screen)):
            return locate(screen,matches,label)
        if step==8:break
        viewport=next(iter(nodes(screen)),None)
        bounds=[] if viewport is None else list(map(int,re.findall(r'\d+',viewport.attrib.get('bounds',''))))
        if len(bounds)!=4:fail('Android wallet viewport unavailable')
        left,top,right,bottom=bounds
        x=(left+right)//2;height=bottom-top
        low,high=top+height*3//4,top+height*2//5
        start,end=(low,high) if step<4 else (high,low)
        adb('shell','input','swipe',str(x),str(start),str(end),'450')
    fail('Android wallet node not visible: '+label)
def wallet_qr_action_geometry(xml,label,resource_id=None):
    def rect(node):
        if node is None:return None
        match=re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]',node.get('bounds',''))
        if match is None:return None
        l,t,r,b=map(int,match.groups())
        return (l,t,r,b) if r>l and b>t else None

    hierarchy=nodes(xml)
    viewport=rect(next(iter(hierarchy),None))
    if resource_id is None:
        candidates=iter(hierarchy)
    else:
        candidates=(node for control in hierarchy
                    if control.get('resource-id','').rsplit('/',1)[-1]==resource_id
                    for node in control.iter('node'))
    for node in candidates:
        if node.get('clickable')!='true':continue
        labels=node.iter('node') if resource_id else (node,)
        if not any(normalized(candidate.get(key))==normalized(label)
                   for candidate in labels for key in ('text','content-desc')):continue
        bounds=rect(node)
        contained=bool(bounds and viewport and viewport[0]<=bounds[0] and viewport[1]<=bounds[1]
                       and bounds[2]<=viewport[2] and bounds[3]<=viewport[3])
        return viewport, bounds, contained, node.get('enabled')=='true', node.get('visible-to-user')!='false'
    return viewport, None, False, False, False

def qr_soft_keyboard_visible():
    ime=adb('shell','dumpsys','input_method',timeout=8)
    return bool(re.search(r'(?m)^\s*m(?:InputShown|IsInputViewShown)=true\b',ime))

def activate_wallet_qr_action(label, *, resource_id=None, dismiss_keyboard=False):
    ime_open=qr_soft_keyboard_visible()
    ime_after_dismiss=ime_open
    if ime_open and dismiss_keyboard:
        adb('shell','input','keyevent','KEYCODE_BACK')
        time.sleep(0.4)
        # The service can still report an input view while the app control is visible.
        # Keep the signal for diagnosis; require the exact visible action before touching.
        ime_after_dismiss=qr_soft_keyboard_visible()
    for attempt in range(5):
        viewport,bounds,contained,enabled,visible=wallet_qr_action_geometry(ui(),label,resource_id)
        if contained and enabled and visible:
            settled=wallet_qr_action_geometry(ui(),label,resource_id)
            if settled==(viewport,bounds,contained,enabled,visible):
                left,top,right,bottom=bounds
                tap(((left+right)//2,(top+bottom)//2))
                after=wallet_qr_action_geometry(ui(),label,resource_id)
                print(f'ANDROID_QR_ACTION_GEOMETRY={label};ime_was_open:{ime_open};ime_after_dismiss:{ime_after_dismiss};before:{settled};after:{after}')
                return
        if viewport is None or attempt==4:break
        left,top,right,bottom=viewport
        x=(left+right)//2;height=bottom-top
        adb('shell','input','swipe',str(x),str(top+height*3//4),str(x),str(top+height//3),'450')
    print(f'ANDROID_QR_ACTION_GEOMETRY={label};ime_open:{ime_open};viewport:{viewport};bounds:{bounds};contained:{contained};enabled:{enabled};visible:{visible}',file=sys.stderr)
    fail('No stable, enabled QR action was visible in the wallet viewport: '+label)

def assert_local_qr_balances(evidence,expected):
    observed=[]
    for party in ('payer','owner'):
        balance=bank_fixture_request(f'/v1/accounts/{evidence[party+"_account"]}/balance',
            bearer=evidence[party+'_token'],expected=200)
        observed.append(balance.get('balance_minor'))
    if tuple(observed)!=expected:fail('Synthetic payer and recipient balances did not match the expected QR stage')
def qr_payload_values(xml):
    return [node.get('text','') for node in nodes(xml)
            if node.get('focused')=='true' and node.get('class')=='android.widget.EditText']
def qr_payload_visible(xml, expected=None):
    values=qr_payload_values(xml)
    return bool(values) if expected is None else expected in values
def enter_qr_payload(payload):
    initial=wait(qr_payload_visible,'QR payload field focus',10,include_visible_text=False)
    if any(value.startswith('cholokey.qr.') for value in qr_payload_values(initial)):
        fail('QR payload field was not empty before entering the synthetic fixture')
    # Keep key-event bursts short so the focused Flutter field can consume them.
    for offset in range(0,len(payload),48):
        adb('shell','input','text',payload[offset:offset+48])
        time.sleep(.2)
    def matches(xml):
        return qr_payload_visible(xml,payload)
    try:
        wait(matches,'exact synthetic QR payload in the focused input',10,include_visible_text=False)
    except RuntimeError:
        values=qr_payload_values(ui())
        longest=max((len(value) for value in values),default=0)
        prefix_ok=any(value.startswith('cholokey.qr.v1.') for value in values)
        print(f'ANDROID_QR_INPUT_METADATA=focused_nodes:{len(values)};length:{longest};expected_length:{len(payload)};prefix:{prefix_ok}',
              file=sys.stderr)
        raise
def pay_local_qr(evidence):
    assert_local_qr_balances(evidence,(1000,0))
    payload_field=find_wallet_node('wallet-qr-payload',resource_id=True)
    tap(payload_field)
    enter_qr_payload(evidence['qr_payload'])
    print('ANDROID LOCAL QR INPUT PASS: exact payload verified without logging its value')
    activate_wallet_qr_action('Verificar y revisar QR',resource_id='wallet-qr-preview',dismiss_keyboard=True)
    fault_path=os.environ.get('P24_ANDROID_QR_FAULT_STATUS')
    if fault_path:
        marker=Path(fault_path)
        try:
            preview_status=await_qr_marker(marker.with_suffix('.preview'), 'QR preview did not reach the disposable bank')
        except RuntimeError:
            print_qr_preview_diagnostics()
            raise
        if preview_status!='200':
            status=preview_status if re.fullmatch(r'[1-5][0-9]{2}',preview_status) else 'unavailable'
            fail('Disposable bank QR preview status: '+status)
        print('ANDROID LOCAL QR PREVIEW API PASS: upstream returned HTTP 200')
    find_wallet_node('Destinatario verificado:')
    find_wallet_node('Importe: 2.50 USD')
    assert_local_qr_balances(evidence,(1000,0))
    activate_wallet_qr_action('Confirmar pago',resource_id='wallet-qr-confirm')
    if fault_path:
        if await_qr_marker(marker, 'Disposable bank did not commit a local payment with a hidden response')!='committed_response_hidden':
            fail('Disposable QR fault did not hide the first committed payment response')
        find_wallet_node('Reintentar con la misma clave')
        assert_local_qr_balances(evidence,(750,250))
        print('ANDROID LOCAL QR COMMIT PASS: bank committed once and the first response was hidden')
        restart_wallet_for_qr_replay(evidence)
        find_wallet_node('Reintentar con la misma clave')
        print('ANDROID LOCAL QR REOPEN PASS: the original account recovered its pending action after restart')
        other=evidence['other_identity']
        switch_wallet_identity(other,require_form=True)
        find_wallet_node('Verificar y revisar QR')
        assert_local_qr_balances(evidence,(750,250))
        print('ANDROID LOCAL QR ISOLATION PASS: second identity showed its own account and a fresh QR preview action')
        switch_wallet_identity(evidence)
        find_wallet_node('Reintentar con la misma clave')
        activate_wallet_qr_action('Reintentar con la misma clave',resource_id='wallet-qr-confirm')
    find_wallet_node('Estado informado por el banco: COMPLETED')
    assert_local_qr_balances(evidence,(750,250))
    if fault_path:
        if not marker.exists() or marker.read_text().strip()!='same_payment_replayed':
            fail('Synthetic QR response was not replayed with the original payment identity')
        print('ANDROID LOCAL QR REPLAY PASS: same request and payment identity after process restart')
    print('ANDROID LOCAL QR PASS: preview preserved balances; one confirmed local debit and credit')
def summarize_qr_preview_diagnostics(raw):
    pattern=re.compile(r'P24_ANDROID_DIAG (qr_preview=(?:invoked client=(?:true|false) token_present=(?:true|false) '
                       r'payload_present=(?:true|false) busy=(?:true|false)|response_parsed|render_state_ready|'
                       r'failed status=(?:[1-5][0-9]{2}|none))|qr_preview_button_pressed=true|qr_payload_tap=true)$')
    events=[]
    for line in raw.splitlines():
        match=pattern.search(line.rstrip())
        if match and match[1] not in events:events.append(match[1])
    return ';'.join(events) or 'none'

def summarize_qr_focus_diagnostics(raw):
    pattern=re.compile(r'P24_ANDROID_DIAG (qr_payload_focus=(?:true|false)|qr_payload_tap=true|'
                       r'qr_preview_button_pressed=true)$')
    states=[]
    for line in raw.splitlines():
        match=pattern.search(line.rstrip())
        if match and (not states or states[-1]!=match[1]):states.append(match[1])
    return ','.join(states[-4:]) or 'none'

def print_qr_preview_diagnostics():
    raw=adb('logcat','-d','-s','flutter:I',timeout=20)
    print('ANDROID_QR_PREVIEW_APP='+summarize_qr_preview_diagnostics(raw),file=sys.stderr)
    print('ANDROID_QR_PAYLOAD_FOCUS='+summarize_qr_focus_diagnostics(raw),file=sys.stderr)

def await_qr_marker(marker, missing):
    deadline=time.monotonic()+15
    while time.monotonic()<deadline:
        if marker.exists():
            status=marker.read_text().strip()
            if status:return status
        time.sleep(.25)
    fail(missing)
def wallet_account_visible(xml,evidence):
    return f"•••• {evidence['account_suffix']} · {evidence['currency']}" in xml and 'Cuenta de origen' in xml

def wallet_sign_in_visible(xml):
    return any(is_sign_in_action(node.attrib) for node in nodes(xml))

def sign_in_again(screen,evidence,*,require_form):
    tap(locate(screen,is_sign_in_action,'wallet sign-in'))
    last_screen=[screen]
    def own_account(xml):return wallet_account_visible(xml,evidence)
    def form_visible(xml):
        last_screen[0]=xml
        return any(is_keycloak_input_action(node.attrib,'username') for node in nodes(xml))
    try:
        screen=wait(lambda xml:form_visible(xml) or (not require_form and own_account(xml)),
                    'expected Keycloak form or own account',75,include_visible_text=False)
    except RuntimeError:
        print('ANDROID_KEYCLOAK_NODE_SUMMARY='+summarize_keycloak_input_nodes(last_screen[0]),file=sys.stderr)
        raise
    if form_visible(screen):
        enter_keycloak_credentials(screen,evidence['username'],evidence['password'])
        inputs=summarize_keycloak_input_state(ui(),evidence['username'],evidence['password'])
        if 'mismatch' in inputs:fail('Keycloak reauthentication form inputs did not match')
        submit_keycloak_form(ui())
        wait(own_account,'expected own account after reauthentication',90,include_visible_text=False)

def restart_wallet_for_qr_replay(evidence):
    package='com.example.cholopay_wallet'
    adb('shell','am','force-stop',package)
    adb('shell','am','start','-W','-n',package+'/.MainActivity')
    screen=wait(lambda xml:wallet_account_visible(xml,evidence) or wallet_sign_in_visible(xml),
                'wallet after process restart',60,include_visible_text=False)
    if not wallet_account_visible(screen,evidence):sign_in_again(screen,evidence,require_form=False)

def switch_wallet_identity(evidence, *, require_form=False):
    tap(find_wallet_node('Cerrar sesión'))
    screen=wait(wallet_sign_in_visible,'wallet sign-in after logout',75,include_visible_text=False)
    # A returning browser SSO session is accepted only if the expected identity's
    # distinctive bank-owned account becomes visible; a different subject cannot pass.
    sign_in_again(screen,evidence,require_form=require_form)
def main():
    if '--verify-ui-fixture' in sys.argv:
        fixture=Path(sys.argv[sys.argv.index('--verify-ui-fixture')+1])
        position=locate(fixture.read_text(),is_sign_in_action,'wallet sign-in accessible action')
        if position[0]<0 or position[1]<0:fail('sign-in fixture has invalid clickable bounds')
        print('UI LOCATOR UNIT PASS: observed sanitized dump identifies a clickable sign-in node')
        return
    if '--verify-chrome-skip-fixture' in sys.argv:
        fixture=Path(sys.argv[sys.argv.index('--verify-chrome-skip-fixture')+1])
        position=locate(fixture.read_text(),is_chrome_skip_action,'Chrome first-run skip action')
        if position[0]<0 or position[1]<0:fail('Chrome skip fixture has invalid clickable bounds')
        print('CHROME SKIP LOCATOR UNIT PASS: observed first-run dump exposes a clickable user-facing skip action')
        return
    if '--verify-visible-redaction-fixture' in sys.argv:
        fixture=Path(sys.argv[sys.argv.index('--verify-visible-redaction-fixture')+1])
        visible=redacted_visible_text(fixture.read_text(),('synthetic-user','synthetic-password'))
        jwt='a'*20+'.'+'b'*10+'.'+'c'*10
        if any(secret in visible for secret in ('synthetic-user','synthetic-password','one-time-code','secret-bearer','synthetic-account-id','synthetic-session-id',jwt)):
            fail('visible-text diagnostic redaction left sensitive fixture content')
        print('DIAGNOSTIC REDACTION UNIT PASS: credentials, OAuth query, bearer, identifiers, and JWT fixture values are redacted')
        return
    if '--verify-activity-summary-fixture' in sys.argv:
        fixture=Path(sys.argv[sys.argv.index('--verify-activity-summary-fixture')+1])
        summary=summarize_active_activity(fixture.read_text())
        if summary!='com.example.wallet/.MainActivity':
            fail('active-activity summary did not isolate the top resumed component')
        resumed='mResumedActivity: ActivityRecord{7ad u0 com.example.wallet/.MainActivity t55}'
        if summarize_active_activity(resumed)!='com.example.wallet/.MainActivity':
            fail('active-activity summary did not fall back to the resumed component')
        if summarize_active_activity('no resumed activity')!='unknown':
            fail('missing active-activity summary did not stay unknown')
        if 'hidden-code' in summary or 'hidden-token' in summary:
            fail('active-activity summary leaked intent data')
        print('ACTIVE ACTIVITY SUMMARY UNIT PASS: component-only output and unknown fallback')
        return
    if '--verify-login-events-fixture' in sys.argv:
        fixture=Path(sys.argv[sys.argv.index('--verify-login-events-fixture')+1])
        summary=summarize_login_events(fixture.read_text())
        expected='all=LOGIN_ERROR,LOGIN,CODE_TO_TOKEN,CODE_TO_TOKEN_ERROR,LOGIN;wallet=LOGIN_ERROR,LOGIN,CODE_TO_TOKEN,CODE_TO_TOKEN_ERROR;unmatched=1'
        if summary!=expected:
            fail('login-event summary did not distinguish all and wallet-client types')
        if any(secret in summary for secret in ('synthetic-user','synthetic-user-id','synthetic-session-id','invalid_user_credentials','secret-error','other-user')):
            fail('login-event summary exposed identity or error details')
        if summarize_login_events('[]')!='all=none;wallet=none;unmatched=0' or summarize_login_events('{invalid')!='unavailable':
            fail('login-event summary empty/invalid cases are incorrect')
        print('LOGIN EVENT SUMMARY UNIT PASS: type-only client split, empty and invalid handling')
        return
    if '--verify-keycloak-submit' in sys.argv:
        valid={'resource-id':'kc-login','clickable':'true','enabled':'true','visible-to-user':'true','bounds':'[100,400][800,500]'}
        if not is_keycloak_submit_action(valid):
            fail('visible Keycloak submit action was rejected')
        invalid=({'resource-id':'kc-login','clickable':'false'},
                 {'resource-id':'kc-login','clickable':'true','enabled':'false'},
                 {'resource-id':'kc-login','clickable':'true','visible-to-user':'false'},
                 {'resource-id':'other','clickable':'true'})
        if any(is_keycloak_submit_action(attrs) for attrs in invalid):
            fail('hidden, disabled, or unrelated Keycloak node was accepted as submit')
        print('KEYCLOAK SUBMIT LOCATOR UNIT PASS: only visible, enabled, clickable kc-login is accepted')
        return
    if '--verify-runner-cleanup-fixture' in sys.argv:
        root=Path(__file__).parent
        android=(root/'run_p24_android_wallet_acceptance.sh').read_text()
        bank=(root/'run_p24_oidc_bank_acceptance.sh').read_text()
        operator=(root/'run_p24_oidc_operator_acceptance.sh').read_text()
        web=(root/'run_p24_oidc_web_acceptance.sh').read_text()
        docs=(root/'README.md').read_text()
        for label,script in (('Android',android),('bank',bank),('operator',operator)):
            if 'docker rm -fv "$' not in script:
                fail(f'{label} runner does not remove owned container anonymous volumes')
            if "trap 'exit 130' INT" not in script or "trap 'exit 143' TERM" not in script:
                fail(f'{label} runner signal traps do not preserve conventional exit status')
        if 'kill "$EMU_PID"' not in android or 'wait "$EMU_PID"' not in android:
            fail('Android cleanup lacks owned emulator PID fallback')
        if "trap 'exit 130' INT" not in web or "trap 'exit 143' TERM" not in web:
            fail('web runner signal traps do not preserve conventional exit status')
        if not all(term in docs for term in ('Flutter installed', 'Android SDK command-line tools', 'Android 36.1', 'Play Store x86_64', 'ANDROID_SDK_ROOT')):
            fail('Android host prerequisites documentation is incomplete')
        print('RUNNER CLEANUP UNIT PASS: PID, owned volumes and all runner signal contracts')
        print('ANDROID PREREQUISITES DOC UNIT PASS: Flutter, SDK path and API 36.1 Play Store x86_64')
        return
    if '--verify-timeout-redaction' in sys.argv:
        from unittest.mock import patch
        with patch(__name__+'.subprocess.run', side_effect=subprocess.TimeoutExpired(['adb','input','text','fixture-secret'], 1)):
            try: adb('shell','input','text','fixture-secret',timeout=1)
            except RuntimeError as exc:
                if str(exc) != 'isolate ADB command timed out at shell': fail('ADB timeout diagnostic was not fixed and redacted')
            else: fail('ADB timeout fixture did not fail')
        with patch(__name__+'.subprocess.run', side_effect=subprocess.TimeoutExpired(['kcadm','--password','fixture-secret'], 1)):
            try: run_admin_command(('set-password','--password','fixture-secret'))
            except RuntimeError as exc:
                if str(exc) != 'isolated Keycloak admin command timed out at set-password': fail('Keycloak timeout diagnostic was not fixed and redacted')
            else: fail('Keycloak timeout fixture did not fail')
        print('TIMEOUT REDACTION UNIT PASS: ADB and Keycloak timeout diagnostics omit command arguments')
        return
    if '--verify-synthetic-credentials' in sys.argv:
        suffix,username,password=synthetic_login_credentials()
        if not re.fullmatch(r'[0-9a-f]{10}',suffix) or not re.fullmatch(r'androidwallet[0-9a-f]{10}',username) or not re.fullmatch(r'[0-9a-f]{36}',password):
            fail('synthetic Android login credentials are not limited to safe hexadecimal text')
        print('SYNTHETIC LOGIN TEXT UNIT PASS: username and password contain only lowercase letters and digits')
        return
    if '--verify-login-input-state' in sys.argv:
        username='androidwallet12345';password='abcdef123456'
        masked='•'*len(password)
        input_attrs='class="android.widget.EditText" clickable="true" focusable="true" enabled="true" visible-to-user="true"'
        xml=f'<hierarchy><node resource-id="username" {input_attrs} text="{username}"/><node resource-id="password" {input_attrs} text="{masked}"/></hierarchy>'
        summary=summarize_keycloak_input_state(xml,username,password)
        if summary!='username=match;password=masked-length-match':
            fail('sanitized Keycloak input state did not recognize matching username and masked password length')
        mismatch=f'<hierarchy><node resource-id="username" {input_attrs} text="someone"/><node resource-id="password" {input_attrs} text="***"/></hierarchy>'
        if summarize_keycloak_input_state(mismatch,username,password)!='username=mismatch;password=unavailable':
            fail('sanitized Keycloak input state did not distinguish username mismatch from hidden password text')
        placeholders=f'<hierarchy><node resource-id="username" {input_attrs} text="Username or email"/><node resource-id="password" {input_attrs} text="Password"/></hierarchy>'
        if summarize_keycloak_input_state(placeholders,username,password)!='username=unavailable;password=unavailable':
            fail('Keycloak placeholders were incorrectly treated as entered credential mismatches')
        empty=f'<hierarchy><node resource-id="username" {input_attrs} text=""/><node resource-id="password" {input_attrs} text=""/></hierarchy>'
        if summarize_keycloak_input_state(empty,username,password)!='username=unavailable;password=unavailable':
            fail('empty Keycloak input state was not reported as unavailable')
        if username in summary or password in summary:
            fail('sanitized Keycloak input state exposed synthetic credential text')
        print('KEYCLOAK INPUT STATE UNIT PASS: match/mask/mismatch only; credential values omitted')
        return
    if '--verify-keycloak-input-locator' in sys.argv:
        valid={'resource-id':'username','class':'android.widget.EditText','clickable':'true','focusable':'true','enabled':'true','visible-to-user':'true'}
        if not is_keycloak_input_action(valid,'username'):
            fail('visible username EditText was rejected')
        password={**valid,'resource-id':'password'}
        if not is_keycloak_input_action(password,'password'):
            fail('visible password EditText was rejected')
        invalid=({'resource-id':'username','class':'android.widget.TextView','clickable':'true'},
                 {'resource-id':'username','class':'android.widget.EditText','enabled':'false'},
                 {'resource-id':'username','class':'android.widget.EditText','visible-to-user':'false'},
                 {'resource-id':'other','class':'android.widget.EditText','clickable':'true'})
        if any(is_keycloak_input_action(attrs,'username') for attrs in invalid):
            fail('non-editable, hidden, disabled, or unrelated node was accepted as a Keycloak input')
        print('KEYCLOAK INPUT LOCATOR UNIT PASS: only visible, enabled, focused text inputs are accepted')
        return
    if '--verify-keycloak-node-summary' in sys.argv:
        xml='<hierarchy><node resource-id="username" class="android.widget.EditText" text="synthetic-user-secret" clickable="true" focusable="true" enabled="true" visible-to-user="true"/><node resource-id="password" class="android.widget.EditText" text="synthetic-password-secret" focusable="true" enabled="true" visible-to-user="true"/><node resource-id="kc-login" class="android.widget.Button" text="Sign in" clickable="true" enabled="true" visible-to-user="true"/></hierarchy>'
        summary=summarize_keycloak_input_nodes(xml)
        expected='username=1[android.widget.EditText:CFEV];password=1[android.widget.EditText:FEV];submit=1[android.widget.Button:CEV]'
        if summary!=expected:
            fail('Keycloak node summary did not preserve safe class/interaction metadata')
        if any(secret in summary for secret in ('synthetic-user-secret','synthetic-password-secret','Sign in')):
            fail('Keycloak node summary exposed text content')
        if summarize_keycloak_input_nodes('<hierarchy/>')!='username=0[];password=0[];submit=0[]':
            fail('empty Keycloak node summary was not bounded')
        print('KEYCLOAK NODE SUMMARY UNIT PASS: class/interaction metadata only; text omitted')
        return
    if '--verify-keycloak-entry-order' in sys.argv:
        from unittest.mock import patch
        def field(name, y, focused=False):
            return f'<node resource-id="{name}" class="android.widget.EditText" focusable="true" focused="{str(focused).lower()}" bounds="[0,{y}][20,{y+20}]"/>'
        initial='<hierarchy>'+field('username',10)+field('password',100)+'</hierarchy>'
        moved='<hierarchy>'+field('username',10,True)+field('password',50)+'</hierarchy>'
        focused='<hierarchy>'+field('password',50,True)+'</hierarchy>'
        actions=[]
        with patch(__name__+'.ui', side_effect=[moved,moved,focused]), patch(__name__+'.tap', side_effect=lambda p:actions.append(('tap',p))), patch(__name__+'.adb', side_effect=lambda *args:actions.append(args)):
            enter_keycloak_credentials(initial,'fixture-user','fixture-password')
        expected=[('tap',(10,20)),('shell','input','text','fixture-user'),('shell','input','keyevent','KEYCODE_TAB'),('shell','input','text','fixture-password')]
        if actions!=expected:
            fail('Keycloak credential entry did not use keyboard navigation to password')
        print('KEYCLOAK ENTRY ORDER UNIT PASS: keyboard navigation and focus before text entry')
        return
    if '--verify-keycloak-submit-focus' in sys.argv:
        from unittest.mock import patch
        button='<node resource-id="kc-login" clickable="true" focused="{}"/>'
        unfocused='<hierarchy>'+button.format('false')+'</hierarchy>'
        focused='<hierarchy>'+button.format('true')+'</hierarchy>'
        tab=('shell','input','keyevent','KEYCODE_TAB')
        activate=('shell','input','keyevent','KEYCODE_SPACE')
        with patch(__name__+'.ui', side_effect=[unfocused,focused]), patch(__name__+'.adb') as send:
            submit_keycloak_form(unfocused)
            if [call.args for call in send.call_args_list]!=[tab,tab,activate]:
                fail('Keycloak submit activated without first focusing the sign-in button')
        with patch(__name__+'.ui', return_value=unfocused), patch(__name__+'.adb') as send:
            try:submit_keycloak_form(unfocused)
            except RuntimeError as exc:
                if str(exc)!='Keycloak sign-in button did not receive keyboard focus':raise
            else:fail('unfocused Keycloak submit did not fail')
            if [call.args for call in send.call_args_list]!=[tab]*4:
                fail('Keycloak submit was not bounded to four focus steps')
        print('KEYCLOAK SUBMIT FOCUS UNIT PASS: only the focused button is activated')
        return
    if '--verify-keycloak-http-summary' in sys.argv:
        prefix='/realms/cholopay-local'
        sample=f'''P24_HTTP GET {prefix}/.well-known/openid-configuration 200
P24_HTTP GET {prefix}/protocol/openid-connect/auth 200
P24_HTTP POST {prefix}/login-actions/authenticate?session_code=synthetic-secret 302
P24_HTTP GET {prefix}/login-actions/required-action?execution=VERIFY_PROFILE 200
P24_HTTP POST {prefix}/protocol/openid-connect/token 400
P24_HTTP POST /ignored/synthetic-secret 500'''
        expected='discovery=200;authorization=200;form_post=302;required_action=200;token_post=400'
        if summarize_keycloak_http(sample)!=expected or summarize_keycloak_http('unexpected log')!='unavailable':
            fail('Keycloak HTTP summary did not isolate OIDC routes and status codes')
        print('KEYCLOAK HTTP SUMMARY UNIT PASS: route categories and status codes only')
        return
    if '--verify-keycloak-profile' in sys.argv:
        from unittest.mock import Mock
        admin=Mock()
        create_keycloak_user(admin,'fixture-wallet')
        admin.assert_called_once_with('create','users','-r','cholopay-local','-s','username=fixture-wallet',
            '-s','enabled=true','-s','emailVerified=true','-s','email=fixture-wallet@example.invalid',
            '-s','firstName=Wallet','-s','lastName=Acceptance')
        print('KEYCLOAK PROFILE UNIT PASS: synthetic user is created with a complete named profile')
        return
    if '--verify-qr-preview-diagnostics' in sys.argv:
        invocation='invoked client=true token_present=true payload_present=true busy=false'
        raw='\n'.join('I/flutter: P24_ANDROID_DIAG qr_preview='+event for event in
            (invocation,invocation,'failed status=422','failed status=422 fixture-secret',
             'unexpected token=fixture-secret','response_parsed','render_state_ready'))
        expected=';'.join('qr_preview='+event for event in
                          (invocation,'failed status=422','response_parsed','render_state_ready'))
        if summarize_qr_preview_diagnostics(raw)!=expected or summarize_qr_preview_diagnostics('fixture-secret')!='none':
            fail('Android QR preview diagnostic emitted unapproved content or dropped an approved marker')
        focus_raw='\n'.join('I/flutter: P24_ANDROID_DIAG qr_payload_focus='+state
                             for state in ('false','true','true','false','true'))
        if summarize_qr_focus_diagnostics(focus_raw)!='qr_payload_focus=false,qr_payload_focus=true,qr_payload_focus=false,qr_payload_focus=true' or \
                summarize_qr_focus_diagnostics('fixture-secret')!='none':
            fail('QR focus diagnostic emitted content outside the closed state set')
        print('ANDROID QR PREVIEW DIAGNOSTICS UNIT PASS: only fixed flags, HTTP status and focus transitions')
        return
    if '--verify-qr-input-focus' in sys.argv:
        def field(text,focused=True,kind='android.widget.EditText'):
            return f'<hierarchy><node class="{kind}" focused="{str(focused).lower()}" text="{text}"/></hierarchy>'
        payload='cholokey.qr.v1.ZmFrZQ'
        if not qr_payload_visible(field(payload),payload):fail('QR input exact-match fixture was rejected')
        if any(qr_payload_visible(xml,payload) for xml in (field(payload+'x'),field(payload,False),
                                                          field(payload,kind='android.widget.TextView'))):
            fail('QR input accepted an incorrect, unfocused or non-editable fixture')
        from unittest.mock import patch
        payload='cholokey.qr.v1.'+'Ab_-09'*24
        with patch(__name__+'.ui',side_effect=[field(''),field(payload)]), \
                patch(__name__+'.adb') as send, patch('time.sleep'):
            enter_qr_payload(payload)
        chunks=[call.args[3] for call in send.call_args_list if call.args[:3]==('shell','input','text')]
        if ''.join(chunks)!=payload or len(chunks)<2 or any(len(chunk)>48 for chunk in chunks):
            fail('Segmented QR input did not send the entire payload in bounded bursts')
        visible=('<hierarchy><node bounds="[0,0][384,700]"><node resource-id="wallet-qr-preview">'
                 '<node enabled="true" clickable="true" text="Otra acción" bounds="[90,80][310,140]"/>'
                 '<node enabled="true" clickable="true" focused="false" bounds="[40,200][300,260]" '
                 'content-desc="Verificar y revisar QR"/></node></node></hierarchy>')
        clipped=visible.replace('[40,200][300,260]','[40,690][300,725]')
        ime=('shell','dumpsys','input_method')
        back=('shell','input','keyevent','KEYCODE_BACK')
        swipe=('shell','input','swipe','192','525','192','233','450')
        touch=('shell','input','tap','170','230')
        with patch(__name__+'.ui',side_effect=[clipped,visible,visible,visible]), \
                patch(__name__+'.adb',side_effect=['mInputShown=true','','mInputShown=false','','']) as send, patch('time.sleep'):
            activate_wallet_qr_action('Verificar y revisar QR',resource_id='wallet-qr-preview',dismiss_keyboard=True)
        if [call.args for call in send.call_args_list]!=[ime,back,ime,swipe,touch]:
            fail('QR preview did not dismiss the IME and scroll the stable control into view before tapping')
        with patch(__name__+'.ui',return_value=clipped), \
                patch(__name__+'.adb',return_value='mInputShown=false') as send, patch('time.sleep'):
            try:activate_wallet_qr_action('Verificar y revisar QR',resource_id='wallet-qr-preview',dismiss_keyboard=True)
            except RuntimeError:pass
            else:fail('Clipped QR preview unexpectedly activated')
        if [call.args for call in send.call_args_list]!=[ime]+[swipe]*4:
            fail('QR preview scroll was not bounded to four swipes')
        confirm=visible.replace('wallet-qr-preview','wallet-qr-confirm').replace('Verificar y revisar QR','Confirmar pago')
        with patch(__name__+'.ui',side_effect=[confirm,confirm,confirm]), \
                patch(__name__+'.adb',return_value='mInputShown=true') as send, patch('time.sleep'):
            activate_wallet_qr_action('Confirmar pago', resource_id='wallet-qr-confirm')
        if [call.args for call in send.call_args_list]!=[ime,touch]:
            fail('Do not send Back to a confirmed visible action without an active QR text edit')
        retry=confirm.replace('Confirmar pago','Reintentar con la misma clave')
        retry=retry.replace('content-desc="Reintentar con la misma clave"/>',
                            '><node text="Reintentar con la misma clave"/></node>')
        with patch(__name__+'.ui',side_effect=[retry,retry,retry]), \
                patch(__name__+'.adb',return_value='mInputShown=true') as send:
            activate_wallet_qr_action('Reintentar con la misma clave',resource_id='wallet-qr-confirm')
        if [call.args for call in send.call_args_list]!=[ime,touch]:
            fail('QR replay did not find a retry label nested in the native confirmation action')
        print('ANDROID QR INPUT UNIT PASS: bounded input, exact value and stable in-viewport QR actions')
        return
    if '--verify-local-qr-contract' in sys.argv:
        from unittest.mock import Mock,patch
        request=Mock(side_effect=[{'accounts':[{'account_id':'payee'}],'access_token':'fixture-bearer'},
            {'state':'APPLIED'},{'keyId':'fixture-key'},{'payload':'cholokey.qr.v1.ZmFrZQ','environment':'synthetic'}])
        with patch(__name__+'.bank_fixture_request',request):
            result=prepare_local_qr('fixture','payer')
        paths=[entry.args[0] for entry in request.call_args_list]
        if paths!=['/v1/customers','/internal/v1/sandbox/funding','/v1/keys','/v1/keys/fixture-key/qr/dynamic']:
            fail('Android QR fixture did not use the public owner QR and sandbox funding APIs')
        if result['qr_payload']!='cholokey.qr.v1.ZmFrZQ' or request.call_args.kwargs['body']['amountMinor']!=250:
            fail('Android QR fixture did not preserve the returned payload and intended amount')
        print('ANDROID LOCAL QR CONTRACT UNIT PASS: dynamic QR and sandbox funding routes')
        return
    if '--prepare-only' in sys.argv: setup();return
    if '--capture-ui-only' in sys.argv:
        # Open Chrome directly with a reserved, non-routable test URL; no issuer or bank is needed.
        adb('shell','am','start','-a','android.intent.action.VIEW','-d','https://invalid.invalid','-p','com.android.chrome')
        chrome=wait(is_chrome_first_run,'Chrome first-run screen',45)
        chrome_snapshot=EVIDENCE.parent/'chrome-first-run.xml'
        chrome_snapshot.write_text(sanitized_ui(chrome))
        print('SANITIZED_CHROME_SNAPSHOT_CAPTURED=1')
        return
    evidence=json.loads(EVIDENCE.read_text())
    REDACT_VALUES.extend(evidence.get(key,'') for key in
        ('username','password','qr_payload','payer_token','owner_token','payer_account','owner_account'))
    if 'other_identity' in evidence:
        REDACT_VALUES.extend(evidence['other_identity'][key] for key in ('username','password','account_suffix'))
    # The host runner already launched the installed wallet activity.
    screen=wait(lambda s:any(is_sign_in_action(n.attrib) for n in nodes(s)),'wallet login action')
    tap(locate(screen,is_sign_in_action,'wallet sign-in accessible action'))
    screen=wait(lambda s:any('username' in n.attrib.get('resource-id','').lower() for n in nodes(s))
                or any(is_chrome_skip_action(n.attrib) for n in nodes(s)),
                'Keycloak login or Chrome first-run skip action',75)
    skip_nodes=[n.attrib for n in nodes(screen) if is_chrome_skip_action(n.attrib)]
    if skip_nodes:
        tap(locate(screen,is_chrome_skip_action,'Chrome first-run skip action'))
        screen=wait(lambda s:any('username' in n.attrib.get('resource-id','').lower() for n in nodes(s)),
                    'Keycloak username field after Chrome first-run dismissal',75)
    if os.environ.get('P24_ANDROID_KEYCLOAK_FORM_PROBE')=='1':
        print('KEYCLOAK_FORM_NODE_SUMMARY='+summarize_keycloak_input_nodes(screen))
        return
    enter_keycloak_credentials(screen,evidence['username'],evidence['password'])
    screen=ui()
    input_state=summarize_keycloak_input_state(screen,evidence['username'],evidence['password'])
    print(f'KEYCLOAK_INPUT_STATE={input_state}')
    if 'mismatch' in input_state:fail('Keycloak form input did not match the synthetic credential shape')
    submit_keycloak_form(screen)
    print('KEYCLOAK_SUBMIT_ACTION=focused_activation_sent')
    suffix=evidence['account_suffix'];currency=evidence['currency']
    screen=wait(lambda s:suffix in s and currency in s,'own Costa account after Keycloak sign-in attempt',90,
                include_visible_text=False)
    if 'Cuenta de origen' not in screen:fail('account data appeared without account-origin UI label')
    print('ANDROID APP AUTH PASS: Keycloak system-browser login returned through the registered AppAuth callback')
    print(f'OWN ACCOUNT UI PASS: Costa account •••• {suffix} · {currency} rendered; no token/password recorded')
    if os.environ.get('P24_ANDROID_LOCAL_QR')=='1':pay_local_qr(evidence)
if __name__=='__main__':
    try:main()
    except Exception as exc:
        print('ANDROID ACCEPTANCE FAILURE: '+str(exc),file=sys.stderr);raise SystemExit(1)
