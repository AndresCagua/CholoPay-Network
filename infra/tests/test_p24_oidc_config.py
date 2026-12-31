import json
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


class P24OidcConfigTest(unittest.TestCase):
    def test_public_clients_require_pkce_and_access_only_bank_claims(self):
        realm = json.loads((ROOT / 'infra/oidc/realm-cholopay-local.json').read_text())
        self.assertEqual('cholopay-local', realm['realm'])
        self.assertTrue(realm['enabled'])
        self.assertFalse(realm.get('users'))
        clients = {client['clientId']: client for client in realm['clients']}
        for client in clients.values():
            mapper_keys = [(mapper['protocol'], mapper['name']) for mapper in client['protocolMappers']]
            self.assertEqual(len(mapper_keys), len(set(mapper_keys)), client['clientId'])
        self.assertEqual({'wallet-mobile', 'wallet-web', 'operator-web'}, set(clients))
        operator = clients['operator-web']
        self.assertTrue(operator['publicClient'])
        self.assertTrue(operator['standardFlowEnabled'])
        self.assertFalse(operator['implicitFlowEnabled'])
        self.assertFalse(operator['directAccessGrantsEnabled'])
        self.assertFalse(operator.get('serviceAccountsEnabled', False))
        self.assertNotIn('secret', operator)
        self.assertEqual('S256', operator['attributes']['pkce.code.challenge.method'])
        self.assertEqual(['http://localhost:3004/oidc/callback'], operator['redirectUris'])
        self.assertEqual(['http://localhost:3004'], operator['webOrigins'])
        operator_mappers = {mapper['name']: mapper for mapper in operator['protocolMappers']}
        self.assertEqual('operator-api', operator_mappers['operator-api-audience']['config']['included.custom.audience'])
        self.assertEqual('false', operator_mappers['operator-api-audience']['config']['id.token.claim'])
        self.assertEqual('true', operator_mappers['access-token-use']['config']['access.token.claim'])
        self.assertEqual('false', operator_mappers['access-token-use']['config']['id.token.claim'])
        self.assertEqual('token_use', operator_mappers['access-token-use']['config']['claim.name'])
        self.assertEqual('access', operator_mappers['access-token-use']['config']['claim.value'])
        self.assertEqual('operator', realm['roles']['realm'][0]['name'])
        self.assertFalse(realm.get('users'))
        for client in (clients['wallet-mobile'], clients['wallet-web']):
            self.assertTrue(client['publicClient'])
            self.assertTrue(client['standardFlowEnabled'])
            self.assertFalse(client['implicitFlowEnabled'])
            self.assertFalse(client['directAccessGrantsEnabled'])
            self.assertFalse(client.get('serviceAccountsEnabled', False))
            self.assertNotIn('secret', client)
            self.assertEqual('S256', client['attributes']['pkce.code.challenge.method'])
            mappers = {mapper['name']: mapper for mapper in client['protocolMappers']}
            for name in ('bank-api-audience', 'access-token-use'):
                config = mappers[name]['config']
                self.assertEqual('true', config['access.token.claim'])
                self.assertEqual('false', config['id.token.claim'])
            self.assertEqual('bank-api', mappers['bank-api-audience']['config']['included.custom.audience'])
            self.assertEqual('token_use', mappers['access-token-use']['config']['claim.name'])
            self.assertEqual('access', mappers['access-token-use']['config']['claim.value'])
        self.assertEqual(['dev.cholopay.wallet:/oauth2redirect'], clients['wallet-mobile']['redirectUris'])
        self.assertEqual(
            [
                'http://localhost:3001/oidc/callback',
                'http://localhost:3002/oidc/callback',
                'http://localhost:3003/oidc/callback',
                'http://127.0.0.1:3001/oidc/callback',
                'http://127.0.0.1:3002/oidc/callback',
                'http://127.0.0.1:3003/oidc/callback',
            ],
            clients['wallet-web']['redirectUris'],
        )
        self.assertEqual(
            [
                'http://localhost:3001',
                'http://localhost:3002',
                'http://localhost:3003',
                'http://127.0.0.1:3001',
                'http://127.0.0.1:3002',
                'http://127.0.0.1:3003',
            ],
            clients['wallet-web']['webOrigins'],
        )

    def test_wallet_main_activity_inherits_task_affinity_for_appauth_callback(self):
        manifest = ET.parse(ROOT / 'mobile/wallet/android/app/src/main/AndroidManifest.xml')
        attr = '{http://schemas.android.com/apk/res/android}'
        app = manifest.getroot().find('application')
        self.assertIsNotNone(app)
        activities = {activity.get(attr + 'name'): activity for activity in app.findall('activity')}
        self.assertNotIn(attr + 'taskAffinity', activities['.MainActivity'].attrib)
        self.assertNotIn(attr + 'taskAffinity', app.attrib)
        receiver = activities['net.openid.appauth.RedirectUriReceiverActivity']
        self.assertEqual('true', receiver.get(attr + 'exported'))
        self.assertEqual('${appAuthRedirectScheme}', receiver.find('intent-filter/data').get(attr + 'scheme'))

    def test_interbank_acceptance_explicitly_allows_local_owner_http_only(self):
        runner = (ROOT / 'infra/tests/run_p24_oidc_bank_acceptance.sh').read_text()
        setting = '-e CHOLOPAY_QR_OWNER_ALLOW_INSECURE_LOCAL=true \\\n  -e QR_PROTOCOL_RESERVATIONS_ENABLED=true'
        self.assertEqual(runner.count('CHOLOPAY_QR_OWNER_ALLOW_INSECURE_LOCAL=true'), 1)
        self.assertIn(setting, runner)
        self.assertIn('http://bank-core-sierra:8080', runner)

    def test_overlay_is_opt_in_and_local_only(self):
        overlay = (ROOT / 'infra/compose.p24-oidc.yaml').read_text()
        self.assertIn('127.0.0.1:${P24_OIDC_PORT:-8180}:8080', overlay)
        self.assertIn('quay.io/keycloak/keycloak:26.4.7', overlay)
        self.assertIn('CHOLOPAY_OIDC_AUDIENCE: bank-api', overlay)
        self.assertIn('CHOLOPAY_OIDC_ALLOW_INSECURE_LOCAL: "true"', overlay)
        self.assertIn('http://keycloak:8080/realms/cholopay-local/protocol/openid-connect/certs', overlay)
        self.assertIn('P24_KEYCLOAK_ADMIN_PASSWORD:?', overlay)
        self.assertIn('keycloak-data:/opt/keycloak/data/h2', overlay)

    def test_keycloak_volume_init_is_isolated_and_limited_to_empty_volume(self):
        overlay = (ROOT / 'infra/compose.p24-oidc.yaml').read_text()
        init, keycloak = overlay.split('  keycloak-volume-init:\n', 1)[1].split('  keycloak:\n', 1)
        for setting in ('network_mode: none', 'read_only: true', 'cap_drop: [ALL]',
                        'cap_add: [CHOWN]', 'no-new-privileges:true'):
            self.assertIn(setting, init)
        self.assertIn('entries=$$(ls -A /opt/keycloak/data/h2)', init)
        self.assertIn('if [ -z "$$entries" ]; then\n          chown 1000:0 /opt/keycloak/data/h2', init)
        self.assertNotIn('chown -R', init)
        self.assertIn('keycloak-volume-init: {condition: service_completed_successfully}', keycloak)

    def test_local_oidc_startup_includes_interbank_qr_overlay(self):
        readme = (ROOT / 'infra/oidc/README.md').read_text()
        self.assertIn('-f infra/compose.qr-interbank.yaml', readme)
        overlay = (ROOT / 'infra/compose.qr-interbank.yaml').read_text()
        base = (ROOT / 'infra/compose.yaml').read_text()
        template = (ROOT / 'infra/config.env.template').read_text()
        self.assertIn('CHOLOPAY_QR_OWNER_ALLOW_INSECURE_LOCAL: "true"', overlay)
        self.assertIn('QR_OWNER_ROUTES: ${QR_OWNER_ROUTES:-}', base)
        self.assertIn('QR_OWNER_ROUTES=', template)

    def test_persisted_realm_operator_client_repair_is_documented(self):
        readme = (ROOT / 'infra/oidc/README.md').read_text()
        self.assertIn('realm existente', readme)
        self.assertIn('operator-web', readme)
        self.assertIn('actualízalo', readme.lower())

    def test_qr_owner_http_rejection_fixture_is_valid_json(self):
        source = (ROOT / 'bank-core/src/test/java/com/cholopay/bankcore/service/QrOwnerPreviewClientTest.java').read_text()
        self.assertIn('assertNotNull(mapper.readTree(routes)', source)
        routes_line = next(line for line in source.splitlines() if 'String routes=' in line)
        self.assertNotIn(r'\\\"', routes_line)

    def test_costa_localhost_canonicalization_is_copied_and_preserves_path(self):
        dockerfile = (ROOT / 'web/bank-costa/Dockerfile').read_text()
        middleware = (ROOT / 'web/bank-costa/middleware.ts').read_text()
        self.assertIn('COPY middleware.ts ./', dockerfile)
        self.assertIn('canonicalUrl.hostname = "localhost"', middleware)
        self.assertIn('canonicalUrl.port = port', middleware)
        self.assertIn('NextResponse.redirect(canonicalUrl, 307)', middleware)
        self.assertIn('matcher: "/:path*"', middleware)

    def test_oriente_and_sierra_localhost_redirects_preserve_port_and_request_uri(self):
        for bank in ('oriente', 'sierra'):
            nginx = (ROOT / f'web/bank-{bank}/nginx.conf').read_text()
            self.assertIn('^127[.]0[.]0[.]1(:[0-9]+)?$', nginx)
            self.assertIn('return 307 http://localhost$1$request_uri;', nginx)


if __name__ == '__main__':
    unittest.main()
