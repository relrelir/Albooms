// Admin writes to Firestore that the apps do not do (yet): the family settings, family members
// (until the family screen of stage 7), and pairing or unpairing a TV by hand. Since stage 5 the
// admin pairs a TV from the phone app by scanning its QR; `tv` is the fallback.
// Uses the gcloud sign-in of this PC (the project owner); the access token is never printed.
//
//   node scripts/firestore-admin.mjs config <driveFolderId> <adminUid>
//   node scripts/firestore-admin.mjs member <uid> <name> [admin|member]
//   node scripts/firestore-admin.mjs tv <tvId> <name> <pairedByUid>
//   node scripts/firestore-admin.mjs unpair <tvId>      (the TV shows its pairing QR again)
//   node scripts/firestore-admin.mjs thumbs             (stage 9: moves each record's thumb to thumbs/)
//   node scripts/firestore-admin.mjs show
import { execSync } from 'node:child_process';

// With FIRESTORE_EMULATOR_HOST set (as `firebase emulators:exec` does), it works on the emulator's
// demo project instead, for trying a command out.
const EMULATOR = process.env.FIRESTORE_EMULATOR_HOST;
const PROJECT = EMULATOR ? 'demo-family-tv' : 'family-tv-album';
const DOCS = `projects/${PROJECT}/databases/(default)/documents`;
const BASE = EMULATOR ? `http://${EMULATOR}/v1/${DOCS}` : `https://firestore.googleapis.com/v1/${DOCS}`;
const COLORS = ['#E57373', '#64B5F6', '#81C784', '#FFB74D', '#BA68C8', '#4DB6AC'];

// The emulator takes "owner" as a token that passes every rule.
const token = EMULATOR ? 'owner' : execSync(`gcloud auth print-access-token --project=${PROJECT}`, { encoding: 'utf8' }).trim();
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

// Several writes that happen together or not at all.
async function commit(writes) {
  const res = await fetch(`${BASE}:commit`, { method: 'POST', headers, body: JSON.stringify({ writes }) });
  const json = await res.json();
  if (!res.ok) throw new Error(`commit: ${res.status} ${json.error?.message ?? ''}`);
  return json;
}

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
  case 'thumbs': {
    // Until stage 9 the thumbnail was a field of photos/{id}. Each record with one gets thumbs/{id}
    // and loses the field, in one write. updatedAt stays, so the devices do not read every record again.
    let moved = 0;
    let pageToken = '';
    do {
      const page = await call('GET', `photos?pageSize=100${pageToken && `&pageToken=${encodeURIComponent(pageToken)}`}`);
      for (const d of page.documents ?? []) {
        const thumb = d.fields?.thumb;
        if (!thumb) continue;
        const id = d.name.split('/').pop();
        await commit([
          { update: { name: `${DOCS}/thumbs/${id}`, fields: { thumb } } },
          // Only the thumb field changes (it is left out, so it goes); the record must still be there.
          { update: { name: d.name, fields: {} }, updateMask: { fieldPaths: ['thumb'] }, currentDocument: { exists: true } },
        ]);
        moved++;
      }
      pageToken = page.nextPageToken ?? '';
    } while (pageToken);
    console.log(`${moved} thumbnails moved to thumbs/`);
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
    console.log('Usage: config <driveFolderId> <adminUid> | member <uid> <name> [admin|member] | tv <tvId> <name> <pairedByUid> | unpair <tvId> | thumbs | show');
    process.exit(1);
}
