#!/usr/bin/env node
// Installs the Sign in with Apple key on the VPS, so deleting an account also unlinks the app from the user's Apple ID.
// Run on the Mac:  node scripts/set-apple-key.mjs [path/to/AuthKey_XXXXXXXXXX.p8]   (default: the newest one in ~/Downloads)
// Apple checks the key first; nothing on the server changes when Apple refuses it. The key is never printed.
import { createPrivateKey, sign } from 'node:crypto'
import { spawnSync } from 'node:child_process'
import { chmodSync, readFileSync, readdirSync, statSync } from 'node:fs'
import { homedir } from 'node:os'
import { basename, join } from 'node:path'

const TEAM_ID = 'VFCFJC7Y5J'
const CLIENT_ID = 'com.alirezaiyan.vokab'
const VPS = 'root@148.230.109.213'
const APPLE = 'https://appleid.apple.com'

const fail = (message) => { console.error(`✗ ${message}`); process.exit(1) }

function newestDownload() {
  const dir = join(homedir(), 'Downloads')
  const [newest] = readdirSync(dir)
    .filter((name) => /^AuthKey_[A-Z0-9]{10}.*\.p8$/.test(name))
    .map((name) => join(dir, name))
    .sort((a, b) => statSync(b).mtimeMs - statSync(a).mtimeMs)
  return newest ?? fail('No AuthKey_….p8 file in Downloads. Give its path as an argument.')
}

const file = process.argv[2] ?? newestDownload()
const keyId = basename(file).match(/^AuthKey_([A-Z0-9]{10})/)?.[1] ?? fail('Keep the name Apple gave the file (AuthKey_<key id>.p8): the key id comes from it.')
const pem = readFileSync(file, 'utf8')
let key
try { key = createPrivateKey(pem) } catch { fail(`${basename(file)} is not a private key file.`) }

// The same client secret AppleTokenClient builds
const encode = (value) => Buffer.from(JSON.stringify(value)).toString('base64url')
const now = Math.floor(Date.now() / 1000)
const unsigned = `${encode({ alg: 'ES256', kid: keyId })}.${encode({ iss: TEAM_ID, iat: now, exp: now + 300, aud: APPLE, sub: CLIENT_ID })}`
const secret = `${unsigned}.${sign('sha256', Buffer.from(unsigned), { key, dsaEncoding: 'ieee-p1363' }).toString('base64url')}`

// Apple gives out this token only when it accepts the key. Asking with a made-up sign-in code proves nothing:
// Apple looks at the code first and answers the same for a wrong key.
const response = await fetch(`${APPLE}/auth/token`, {
  method: 'POST',
  body: new URLSearchParams({ client_id: CLIENT_ID, client_secret: secret, grant_type: 'client_credentials', scope: 'user.migration' }),
})
const answer = await response.json().catch(() => ({}))
if (!answer.access_token) fail(`Apple refused key ${keyId} (${answer.error ?? response.status}). Is "Sign in with Apple" ticked for it, with ${CLIENT_ID} as the app?`)
console.log(`✓ Apple accepts key ${keyId}`)
chmodSync(file, 0o600)

const body = pem.split('\n').filter((line) => !line.startsWith('-----')).map((line) => line.trim()).join('')
const remote = `set -euo pipefail
umask 077
cd "\${APP_DIR:-/var/www/lexicon-server}"
cp -p .env ".env.bak-$(date +%F-%H%M%S)-apple"
{ grep -vE '^APPLE_(TEAM_ID|SIGN_IN_KEY_ID|SIGN_IN_PRIVATE_KEY)=' .env; cat <<'KEY'
APPLE_TEAM_ID=${TEAM_ID}
APPLE_SIGN_IN_KEY_ID=${keyId}
APPLE_SIGN_IN_PRIVATE_KEY=${body}
KEY
} > .env.new
cat .env.new > .env
rm .env.new
echo "✓ Key saved. Restarting the server; this takes up to 10 minutes"
docker compose up -d --no-build --no-deps app 2>&1 | tail -1
for _ in $(seq 120); do
  [ "$(docker inspect -f '{{.State.Health.Status}}' lexicon-server)" = healthy ] && { echo "✓ Server is healthy with the key"; exit 0; }
  sleep 5
done
echo "✗ Server is not healthy yet: check with 'ali logs'"
exit 1
`
// Over stdin, so the key never shows up in a process list
process.exit(spawnSync('ssh', ['-o', 'ConnectTimeout=10', '-o', 'ServerAliveInterval=15', VPS, 'bash -s'], { input: remote, stdio: ['pipe', 'inherit', 'inherit'] }).status ?? 1)
