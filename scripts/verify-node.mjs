import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';

const root = fileURLToPath(new URL('../', import.meta.url));
const temporary = join(root, 'build', 'tmp');
mkdirSync(temporary, { recursive: true });
const fixture = join(mkdtempSync(join(temporary, 'node-verification-')), 'verification.db');
const db = new DatabaseSync(fixture);
try {
  for (const script of ['hanafuda_cards.sql', 'db/migrations/001_add_game_tables.sql']) {
    db.exec(readFileSync(join(root, script), 'utf8'));
  }
} finally {
  db.close();
}

for (const script of ['samples/verify-data.mjs', 'db/verify-schema.mjs']) {
  const result = spawnSync(process.execPath, [join(root, script), fixture], { cwd: root, stdio: 'inherit' });
  if (result.error) throw result.error;
  console.log(`${script} exit=${result.status}`);
  if (result.status !== 0) process.exit(result.status ?? 1);
}
