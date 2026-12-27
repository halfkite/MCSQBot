import { execFileSync } from 'node:child_process'
import { existsSync, readFileSync, readdirSync, writeFileSync } from 'node:fs'
import { zipSync, unzipSync } from 'fflate'
import assert from 'node:assert/strict'

if (existsSync('../scripts/version.mjs')) execFileSync(process.execPath, ['../scripts/version.mjs', 'check'], {stdio:'inherit'})
const pkg = JSON.parse(readFileSync('package.json', 'utf8'))
const files = {}
function include(path, source = path) {
  files[path] = readFileSync(source)
}

// LLBot reads the manifest at the ZIP root. Only ship runtime files.
const { devDependencies, scripts, ...manifest } = pkg
files['package.json'] = Buffer.from(JSON.stringify(manifest, null, 2) + '\n')
include('README.md')
include('LICENSE', '../LICENSE')
for (const file of [pkg.main, 'dist/connection.js', 'dist/panel.js', pkg.llbot.webui]) include(file)
for (const file of ['package.json','LICENSE','index.js','wrapper.mjs','browser.js',...readdirSync('node_modules/ws/lib').map(f=>'lib/'+f)])
  include('node_modules/ws/'+file)
include('node_modules/rcon-client/package.json')
for (const name of readdirSync('node_modules/rcon-client/lib')) {
  if (name.endsWith('.js')) include('node_modules/rcon-client/lib/' + name)
}
for (const file of ['package.json', 'LICENSE', 'index.d.ts']) include('node_modules/typed-emitter/' + file)

const output = pkg.name + '-' + pkg.version + '.zip'
writeFileSync(output, zipSync(files, { level: 9 }))
const entries = unzipSync(readFileSync(output))
const installed = JSON.parse(Buffer.from(entries['package.json']).toString('utf8'))
for (const path of [installed.main, installed.llbot.webui, 'node_modules/ws/wrapper.mjs', 'dist/panel.js', 'node_modules/rcon-client/lib/index.js']) {
  assert.ok(entries[path]?.length, 'Missing runtime file: ' + path)
}
assert.ok(!Object.keys(entries).some(p => p.startsWith('package/') || /\.(tgz|zip|tar|gz)$/i.test(p)))
console.log(output + ' · verified root manifest and entry points')
