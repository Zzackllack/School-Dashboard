import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { delimiter, join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const runner = fileURLToPath(new URL('./maven-ci.sh', import.meta.url));
const settings = fileURLToPath(new URL('../.github/maven-central-mirror.xml', import.meta.url));
const centralFailure = '[FATAL] Could not transfer artifact from/to central (https://repo.maven.apache.org/maven2): HTTP Status: 429';

function runMavenTest(t, directStatus, firstOutput, mirrorStatus = 0) {
  const directory = mkdtempSync(join(tmpdir(), 'school-dashboard-maven-ci-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  const callLog = join(directory, 'calls');
  writeFileSync(join(directory, 'mvn'), `#!/bin/bash
printf '%s\\n' "$*" >> "$CALL_LOG"
if [[ " $* " == *" --settings "* ]]; then
  exit "$MIRROR_STATUS"
fi
printf '%s\\n' "$FIRST_OUTPUT"
exit "$DIRECT_STATUS"
`, { mode: 0o755 });
  const result = spawnSync('bash', [runner, '-f', 'Backend/pom.xml', '-DskipTests', 'package'], {
    env: {
      ...process.env,
      PATH: [directory, process.env.PATH].join(delimiter),
      CALL_LOG: callLog,
      DIRECT_STATUS: String(directStatus),
      FIRST_OUTPUT: firstOutput,
      MIRROR_STATUS: String(mirrorStatus),
    },
    encoding: 'utf8',
  });
  assert.ifError(result.error);
  return { ...result, calls: readFileSync(callLog, 'utf8').trim().split('\n') };
}

const posixOnly = { skip: process.platform === 'win32' };
const goal = '-f Backend/pom.xml -DskipTests package';

test('successful CI builds use Maven Central once', posixOnly, (t) => {
  const result = runMavenTest(t, 0, '[INFO] BUILD SUCCESS');
  assert.equal(result.status, 0);
  assert.deepEqual(result.calls, [`--batch-mode -Dstyle.color=never ${goal}`]);
});

test('a Maven Central 429 retries once with strict checksums and the same goals', posixOnly, (t) => {
  const result = runMavenTest(t, 1, centralFailure);
  assert.equal(result.status, 0);
  assert.deepEqual(result.calls, [
    `--batch-mode -Dstyle.color=never ${goal}`,
    `--batch-mode -Dstyle.color=never --strict-checksums --settings ${settings} ${goal}`,
  ]);
});

test('a build failure with an earlier 429 warning is not retried', posixOnly, (t) => {
  const output = centralFailure.replace('[FATAL]', '[WARNING]') + '\n[ERROR] Compilation failed';
  const result = runMavenTest(t, 7, output);
  assert.equal(result.status, 7);
  assert.equal(result.calls.length, 1);
});

test('a failed mirror attempt is surfaced without another retry', posixOnly, (t) => {
  const result = runMavenTest(t, 1, centralFailure, 8);
  assert.equal(result.status, 8);
  assert.equal(result.calls.length, 2);
});
