// One-off: creates the imperial_bank database on the same Postgres server as the ECommerce project.
// Credentials are read from that project's .env; nothing is printed.
const fs = require('fs');
const { Client } = require('C:/Muni/Git/ECommerce/node_modules/pg');
const env = fs.readFileSync('C:/Muni/Git/ECommerce/.env', 'utf8');
const url = env.match(/^DATABASE_URL=(.*)$/m)[1].trim();
(async () => {
  const c = new Client({ connectionString: url, ssl: { rejectUnauthorized: false } });
  await c.connect();
  const ex = await c.query("select 1 from pg_database where datname='imperial_bank'");
  if (ex.rowCount) { console.log('database imperial_bank already exists'); }
  else { await c.query('CREATE DATABASE imperial_bank'); console.log('created database imperial_bank'); }
  const r = await c.query("select schema_name from information_schema.schemata where schema_name='imperial_bank'");
  console.log('old imperial_bank schema in neondb present:', r.rowCount === 1);
  await c.end();
})().catch(e => { console.error('ERR', e.message); process.exit(1); });
