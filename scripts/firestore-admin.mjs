// Admin writes to Firestore that the apps do not do (yet): the family settings, family members
// (until the family screen of stage 7), and pairing or unpairing a TV by hand. Since stage 5 the
// admin pairs a TV from the phone app by scanning its QR; `tv` is the fallback.
// Uses the gcloud sign-in of this PC (the project owner); the access token is never printed.
//
//   node scripts/firestore-admin.mjs config <driveFolderId> <adminUid>
//   node scripts/firestore-admin.mjs member <uid> <name> [admin|member]
//   node scripts/firestore-admin.mjs tv <tvId> <name> <pairedByUid>
//   node scripts/firestore-admin.mjs unpair <tvId>      (the TV shows its pairing QR again)
//   node scripts/firestore-admin.mjs show
import { execSync } from 'node:child_process';

const PROJECT = 'family-tv-album';
const BASE = `https://firestore.googleapis.com/v1/projects/${PROJECT}/databases/(default)/documents`;
const COLORS = ['#E57373', '#64B5F6', '#81C784', '#FFB74D', '#BA68C8', '#4DB6AC'];

const token = execSync(`gcloud auth print-access-token --project=${PROJECT}`, { encoding: 'utf8' }).trim();
const headers = { Authorization: `Bearer ${token}`, 'x-goog-user-project': PROJECT, 'Content-Type': 'application/json' };

const str = (v) => ({ stringValue: v });
const now = () => ({ timestampValue: new Date().toISOString() });

async function call(method, path, body) {
  const res = await fetch(`${BASE}/${path}`, { method, headers, body: body && JSON.stringify(body) });
  const json = await res.json();
  if (!res.ok) throw new Error(`${method} ${path}: ${res.status} ${json.error?.message ?? ''}`);
  return json;
}

const write = (path, fields) => call('PATCH', path, { fields });

const [command, ...args] = process.argv.slice(2);
switch (command) {
  case 'config': {
    const [folderId, adminUid] = args;
    await write('family/config', { driveFolderId: str(folderId), adminUid: str(adminUid) });
    console.log('family/config written');
    break;
  }
  case 'member': {
    const [uid, name, role = 'member'] = args;
    const existing = (await call('GET', 'members').catch(() => ({}))).documents ?? [];
    await write(`members/${uid}`, {
      name: str(name),
      role: str(role),
      color: str(COLORS[existing.length % COLORS.length]),
    });
    console.log(`members/${uid} written (${name}, ${role})`);
    break;
  }
  case 'tv': {
    const [tvId, name, pairedBy] = args;
    await write(`tvs/${tvId}`, { name: str(name), pairedBy: str(pairedBy), pairedAt: now() });
    console.log(`tvs/${tvId} written (${name})`);
    break;
  }
  case 'unpair': {
    const [tvId] = args;
    if (!tvId) throw new Error('unpair needs the tvId');
    await call('DELETE', `tvs/${tvId}`);
    console.log(`tvs/${tvId} deleted: the TV is no longer paired`);
    break;
  }
  case 'show': {
    for (const collection of ['members', 'tvs']) {
      const docs = (await call('GET', collection)).documents ?? [];
      console.log(`${collection}: ${docs.length}`);
      for (const d of docs) console.log(`  ${d.name.split('/').pop()}  ${d.fields?.name?.stringValue ?? ''}  ${d.fields?.role?.stringValue ?? ''}`);
    }
    break;
  }
  default:
    console.log('Usage: config <driveFolderId> <adminUid> | member <uid> <name> [admin|member] | tv <tvId> <name> <pairedByUid> | unpair <tvId> | show');
    process.exit(1);
}
