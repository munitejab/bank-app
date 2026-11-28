#!/usr/bin/env node
// Builds docs/test-report.md from the Maven surefire XML reports. No dependencies (Node 20+).
// Usage: node report.mjs [--out docs/test-report.md] [--reports backend/target/surefire-reports] [--src backend/src/test/java]
// Exit code: 0 = all green, 1 = failures/errors, 2 = no reports found.
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';

const arg = (name, dflt) => {
  const i = process.argv.indexOf(`--${name}`);
  return i > -1 && process.argv[i + 1] ? process.argv[i + 1] : dflt;
};
const reportsDir = arg('reports', 'backend/target/surefire-reports');
const srcDir = arg('src', 'backend/src/test/java');
const outFile = arg('out', 'docs/test-report.md');

if (!existsSync(reportsDir)) {
  console.error(`No surefire reports at ${reportsDir}. Run the tests first (bash run-tests.sh).`);
  process.exit(2);
}
const files = readdirSync(reportsDir).filter((f) => /^TEST-.*\.xml$/.test(f));
if (files.length === 0) {
  console.error(`No TEST-*.xml files in ${reportsDir}.`);
  process.exit(2);
}

const unescape = (s) => s.replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&amp;/g, '&');
const attr = (tag, name) => {
  const m = new RegExp(`\\s${name}="([^"]*)"`).exec(tag);
  return m ? unescape(m[1]) : '';
};
const words = (camel) => camel.replace(/([a-z0-9])([A-Z])/g, '$1 $2').toLowerCase();
const secs = (n) => `${n.toFixed(2)}s`;

/** First sentence of the class Javadoc, so the report says what each suite proves. */
function purpose(className) {
  const path = join(srcDir, ...className.split('.')) + '.java';
  if (!existsSync(path)) return '';
  const m = /\/\*\*([\s\S]*?)\*\/\s*(?:public\s+)?(?:abstract\s+)?class/.exec(readFileSync(path, 'utf8'));
  if (!m) return '';
  const text = m[1].split('\n').map((l) => l.replace(/^\s*\*\s?/, '')).join(' ').replace(/\s+/g, ' ').trim();
  const end = text.search(/\.(\s|$)/);
  return end > -1 ? text.slice(0, end + 1) : text;
}

const suites = files.map((f) => {
  const xml = readFileSync(join(reportsDir, f), 'utf8');
  const head = /<testsuite\b[^>]*>/.exec(xml)[0];
  const cases = [];
  const re = /<testcase\b([^>]*?)(\/>|>([\s\S]*?)<\/testcase>)/g;
  for (let m; (m = re.exec(xml)); ) {
    const body = m[3] ?? '';
    const bad = /<(failure|error)\b([^>]*)>/.exec(body);
    cases.push({
      name: attr(m[1], 'name'),
      time: parseFloat(attr(m[1], 'time')) || 0,
      status: bad ? 'FAIL' : /<skipped\b/.test(body) ? 'SKIP' : 'PASS',
      message: bad ? attr(bad[2], 'message').split('\n')[0].slice(0, 300) : '',
    });
  }
  const name = attr(head, 'name');
  return { name, short: name.split('.').pop(), time: parseFloat(attr(head, 'time')) || 0, cases, purpose: purpose(name) };
}).sort((a, b) => a.name.localeCompare(b.name));

const all = suites.flatMap((s) => s.cases.map((c) => ({ ...c, suite: s.short })));
const count = (st) => all.filter((c) => c.status === st).length;
const [passed, failed, skipped] = [count('PASS'), count('FAIL'), count('SKIP')];
const totalTime = suites.reduce((t, s) => t + s.time, 0);
const verdict = failed === 0 ? '**ALL TESTS PASSING**' : `**${failed} FAILING**`;

const L = [];
L.push('# Test report', '');
L.push(`Generated ${new Date().toISOString().replace('T', ' ').slice(0, 19)} UTC from \`${reportsDir}\`.`, '');
L.push(`${verdict}: ${all.length} tests, ${passed} passed, ${failed} failed, ${skipped} skipped, ${secs(totalTime)} total.`, '');
L.push('## By suite', '', '| Suite | Tests | Passed | Failed | Time | What it proves |', '|---|---:|---:|---:|---:|---|');
for (const s of suites) {
  const p = s.cases.filter((c) => c.status === 'PASS').length;
  const f = s.cases.filter((c) => c.status === 'FAIL').length;
  L.push(`| ${s.short} | ${s.cases.length} | ${p} | ${f} | ${secs(s.time)} | ${s.purpose.replace(/\|/g, '\\|')} |`);
}
if (failed > 0) {
  L.push('', '## Failures', '');
  for (const c of all.filter((x) => x.status === 'FAIL')) L.push(`- **${c.suite}.${c.name}**: ${c.message || '(no message)'}`);
}
L.push('', '## Every test', '');
for (const s of suites) {
  L.push(`### ${s.short}`, '');
  for (const c of s.cases) L.push(`- ${c.status === 'PASS' ? '✅' : c.status === 'SKIP' ? '⏭️' : '❌'} ${words(c.name)} _(${secs(c.time)})_`);
  L.push('');
}
const slow = [...all].sort((a, b) => b.time - a.time).slice(0, 5);
L.push('## Slowest tests', '', ...slow.map((c) => `- ${c.suite}.${c.name}: ${secs(c.time)}`), '');

mkdirSync(dirname(outFile), { recursive: true });
writeFileSync(outFile, L.join('\n'));
console.log(`${failed === 0 ? 'PASS' : 'FAIL'}: ${all.length} tests, ${passed} passed, ${failed} failed, ${skipped} skipped -> ${outFile}`);
process.exit(failed === 0 ? 0 : 1);
