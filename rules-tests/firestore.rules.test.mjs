// Checks firestore.rules in the Firestore emulator (npm test). Every role in the family gets
// what it needs and no more; outsiders get nothing. The data here is made up.
import { after, before, beforeEach, describe, test } from 'node:test';
import { readFileSync } from 'node:fs';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from '@firebase/rules-unit-testing';
import {
  Bytes,
  Timestamp,
  collection,
  deleteDoc,
  doc,
  getDoc,
  getDocs,
  serverTimestamp,
  setDoc,
  updateDoc,
  writeBatch,
} from 'firebase/firestore';

const ADMIN = 'admin-uid';
const KID = 'kid-uid';
const OUTSIDER = 'outsider-uid';
const PAIRED_TV = 'paired-tv-uid';
const NEW_TV = 'new-tv-uid';
const NEWCOMER = 'newcomer-uid';
const NEWCOMER_EMAIL = 'newcomer@example.com';
const CODE = 'Abcdefghij0123456789';

let env;

before(async () => {
  env = await initializeTestEnvironment({
    projectId: 'demo-family-tv',
    firestore: { rules: readFileSync(new URL('../firestore.rules', import.meta.url), 'utf8') },
  });
});

after(() => env.cleanup());

beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await setDoc(doc(db, 'family/config'), { driveFolderId: 'folder', adminUid: ADMIN });
    await setDoc(doc(db, `members/${ADMIN}`), { name: 'אבא', role: 'admin', color: '#E57373' });
    await setDoc(doc(db, `members/${KID}`), { name: 'ילד', role: 'member', color: '#64B5F6' });
    await setDoc(doc(db, `tvs/${PAIRED_TV}`), { name: 'סלון', pairedBy: ADMIN, pairedAt: Timestamp.now() });
    await setDoc(doc(db, 'albums/trip'), { name: 'טיול', coverPhotoId: null, createdBy: ADMIN });
    await setDoc(doc(db, 'photos/kid-photo'), sharedPhoto(KID, Timestamp.now()));
    await setDoc(doc(db, 'thumbs/kid-photo'), thumb());
    await setDoc(doc(db, 'photos/drive-photo'), { ...drivePhoto(Timestamp.now()), hidden: true });
    await setDoc(doc(db, `tvs/${PAIRED_TV}/commands/c1`), command(KID, Timestamp.now()));
  });
});

const as = (uid) => env.authenticatedContext(uid).firestore();
// Signed in with Google, as the phone app does (the TVs sign in anonymously).
const withGoogle = (uid, email) =>
  env.authenticatedContext(uid, { email, firebase: { sign_in_provider: 'google.com' } }).firestore();
const anonymous = () => env.unauthenticatedContext().firestore();

function sharedPhoto(uid, updatedAt = serverTimestamp()) {
  return {
    albumId: null,
    uploaderUid: uid,
    takenAt: null,
    uploadedAt: updatedAt,
    updatedAt,
    width: 2560,
    height: 1440,
    hidden: false,
    source: 'share',
    sourceHash: 'hash',
  };
}

const thumb = (size = 100) => ({ thumb: Bytes.fromUint8Array(new Uint8Array(size)) });

// As the apps send a photo: its record and its thumbnail in one write.
function sendWithThumb(db, id, record) {
  const batch = writeBatch(db);
  batch.set(doc(db, `photos/${id}`), record);
  batch.set(doc(db, `thumbs/${id}`), thumb());
  return batch.commit();
}

function drivePhoto(updatedAt = serverTimestamp()) {
  const { uploaderUid, ...rest } = sharedPhoto(null, updatedAt);
  return { ...rest, source: 'drive' };
}

function command(uid, createdAt = serverTimestamp()) {
  return { type: 'next', payload: null, createdBy: uid, createdAt };
}

async function offerCode(tvId, code = CODE, createdAt) {
  if (createdAt) {
    await env.withSecurityRulesDisabled((ctx) => setDoc(doc(ctx.firestore(), `pairing/${tvId}`), { code, createdAt }));
  } else {
    await assertSucceeds(setDoc(doc(as(tvId), `pairing/${tvId}`), { code, createdAt: serverTimestamp() }));
  }
}

function pair(db, tvId, code = CODE, by = ADMIN) {
  const batch = writeBatch(db);
  batch.set(doc(db, `tvs/${tvId}`), { name: 'חדר', pairedBy: by, pairedAt: serverTimestamp(), pairingCode: code });
  batch.delete(doc(db, `pairing/${tvId}`));
  return batch.commit();
}

describe('outsiders get nothing', () => {
  for (const [who, db] of [['signed-in stranger', () => as(OUTSIDER)], ['not signed in', anonymous]]) {
    test(`${who}: no reads`, async () => {
      for (const path of ['family/config', `members/${KID}`, `tvs/${PAIRED_TV}`, 'photos/kid-photo',
        'thumbs/kid-photo', 'albums/trip', `tvs/${PAIRED_TV}/state/current`]) {
        await assertFails(getDoc(doc(db(), path)));
      }
      await assertFails(getDocs(collection(db(), 'photos')));
      await assertFails(getDocs(collection(db(), 'members')));
    });

    test(`${who}: no writes`, async () => {
      await assertFails(setDoc(doc(db(), 'photos/new'), sharedPhoto(OUTSIDER)));
      await assertFails(setDoc(doc(db(), 'thumbs/kid-photo'), thumb()));
      await assertFails(setDoc(doc(db(), `members/${OUTSIDER}`), { name: 'x', role: 'admin' }));
      await assertFails(setDoc(doc(db(), `tvs/${PAIRED_TV}/commands/c2`), command(OUTSIDER)));
      await assertFails(updateDoc(doc(db(), 'photos/kid-photo'), { hidden: true, updatedAt: serverTimestamp() }));
      await assertFails(setDoc(doc(db(), 'family/config'), { driveFolderId: 'other' }));
      await assertFails(deleteDoc(doc(db(), 'photos/kid-photo')));
    });
  }

  test('a stranger may check that they are not a member', async () => {
    await assertSucceeds(getDoc(doc(as(OUTSIDER), `members/${OUTSIDER}`)));
  });
});

describe('family members', () => {
  test('read everything the apps show', async () => {
    const db = as(KID);
    for (const path of ['family/config', `members/${ADMIN}`, `tvs/${PAIRED_TV}`, 'photos/kid-photo',
      'thumbs/kid-photo', 'albums/trip']) {
      await assertSucceeds(getDoc(doc(db, path)));
    }
    await assertSucceeds(getDocs(collection(db, 'photos')));
  });

  test('send a photo record, only as themselves', async () => {
    const db = as(KID);
    await assertSucceeds(setDoc(doc(db, 'photos/new'), sharedPhoto(KID)));
    await assertFails(setDoc(doc(db, 'photos/forged'), sharedPhoto(ADMIN)));
    await assertFails(setDoc(doc(db, 'photos/as-drive'), drivePhoto()));
    await assertFails(setDoc(doc(db, 'photos/old-time'), sharedPhoto(KID, Timestamp.now())));
    await assertFails(setDoc(doc(db, 'photos/extra'), { ...sharedPhoto(KID), note: 'x' }));
    await assertFails(setDoc(doc(db, 'photos/no-album'), { ...sharedPhoto(KID), albumId: 'missing' }));
    // The thumbnail no longer goes in the record.
    await assertFails(setDoc(doc(db, 'photos/with-thumb'), { ...sharedPhoto(KID), ...thumb() }));
  });

  test('send the thumbnail of their own photo only', async () => {
    const db = as(KID);
    await assertSucceeds(sendWithThumb(db, 'new', sharedPhoto(KID)));
    await assertSucceeds(setDoc(doc(db, 'thumbs/kid-photo'), thumb(2000)));
    await assertFails(setDoc(doc(db, 'thumbs/no-record'), thumb()));
    await assertFails(setDoc(doc(db, 'thumbs/drive-photo'), thumb()));
    await assertFails(setDoc(doc(as(ADMIN), 'thumbs/kid-photo'), thumb()));
    await assertFails(setDoc(doc(db, 'thumbs/kid-photo'), thumb(101 * 1024)));
    await assertFails(setDoc(doc(db, 'thumbs/kid-photo'), { ...thumb(), note: 'x' }));
    await assertFails(setDoc(doc(db, 'thumbs/kid-photo'), { thumb: 'not bytes' }));
    await assertFails(deleteDoc(doc(db, 'thumbs/kid-photo')));
  });

  test('hide, restore and move any photo, but not change its content', async () => {
    const admin = as(ADMIN);
    await assertSucceeds(updateDoc(doc(admin, 'photos/kid-photo'), { hidden: true, updatedAt: serverTimestamp() }));
    await assertSucceeds(updateDoc(doc(admin, 'photos/drive-photo'), { hidden: false, albumId: 'trip', updatedAt: serverTimestamp() }));
    await assertFails(updateDoc(doc(admin, 'photos/kid-photo'), { hidden: true }));
    await assertFails(updateDoc(doc(admin, 'photos/kid-photo'), { width: 1, updatedAt: serverTimestamp() }));
    await assertFails(setDoc(doc(admin, 'photos/kid-photo'), sharedPhoto(ADMIN)));
  });

  test('replace a record the TV made, when they sent that file', async () => {
    await assertSucceeds(sendWithThumb(as(KID), 'drive-photo', sharedPhoto(KID)));
    await assertFails(setDoc(doc(as(ADMIN), 'photos/drive-photo'), drivePhoto()));
  });

  test('send commands to a paired TV only, and not read them', async () => {
    const db = as(KID);
    await assertSucceeds(setDoc(doc(db, `tvs/${PAIRED_TV}/commands/c2`), command(KID)));
    await assertSucceeds(setDoc(doc(db, `tvs/${PAIRED_TV}/commands/c5`), { ...command(KID), type: 'setOrder', payload: { order: 'date' } }));
    await assertFails(setDoc(doc(db, `tvs/${NEW_TV}/commands/c2`), command(KID)));
    await assertFails(setDoc(doc(db, `tvs/${PAIRED_TV}/commands/c3`), command(ADMIN)));
    await assertFails(setDoc(doc(db, `tvs/${PAIRED_TV}/commands/c4`), { ...command(KID), type: 'format' }));
    await assertFails(getDoc(doc(db, `tvs/${PAIRED_TV}/commands/c1`)));
  });

  test('open "now on TV" for up to an hour', async () => {
    const db = as(KID);
    const soon = Timestamp.fromMillis(Date.now() + 10 * 60_000);
    const late = Timestamp.fromMillis(Date.now() + 3 * 3600_000);
    await assertSucceeds(updateDoc(doc(db, `tvs/${PAIRED_TV}`), { viewerUntil: soon }));
    await assertSucceeds(updateDoc(doc(db, `tvs/${PAIRED_TV}`), { viewerUntil: Timestamp.now() }));
    await assertSucceeds(getDoc(doc(db, `tvs/${PAIRED_TV}/state/current`)));
    await assertFails(updateDoc(doc(db, `tvs/${PAIRED_TV}`), { viewerUntil: late }));
    await assertFails(updateDoc(doc(db, `tvs/${PAIRED_TV}`), { name: 'שלי' }));
  });

  test('cannot manage the family, TVs or albums', async () => {
    const db = as(KID);
    await assertFails(setDoc(doc(db, `members/${OUTSIDER}`), { name: 'חבר', role: 'member' }));
    await assertFails(updateDoc(doc(db, `members/${KID}`), { role: 'admin' }));
    await assertFails(setDoc(doc(db, 'albums/new'), { name: 'שלי', coverPhotoId: null, createdBy: KID }));
    await assertFails(deleteDoc(doc(db, `tvs/${PAIRED_TV}`)));
    await assertFails(deleteDoc(doc(db, 'photos/kid-photo')));
  });
});

describe('joining the family', () => {
  const request = (name = 'דודה', email = NEWCOMER_EMAIL) => ({ name, email, createdAt: serverTimestamp() });

  test('someone signed in with Google asks to join, only for themselves', async () => {
    const db = withGoogle(NEWCOMER, NEWCOMER_EMAIL);
    await assertSucceeds(setDoc(doc(db, `joinRequests/${NEWCOMER}`), request()));
    await assertSucceeds(getDoc(doc(db, `joinRequests/${NEWCOMER}`)));
    await assertFails(setDoc(doc(db, `joinRequests/${OUTSIDER}`), request()));
    await assertFails(setDoc(doc(db, `joinRequests/${NEWCOMER}`), request('דודה', 'other@example.com')));
    await assertFails(setDoc(doc(db, `joinRequests/${NEWCOMER}`), { ...request(), role: 'admin' }));
    await assertFails(getDocs(collection(db, 'joinRequests')));
    await assertFails(getDoc(doc(db, 'photos/kid-photo')));
  });

  test('a TV or a member does not ask', async () => {
    await assertFails(setDoc(doc(as(NEW_TV), `joinRequests/${NEW_TV}`), request('טלוויזיה', null)));
    await assertFails(setDoc(doc(withGoogle(KID, 'kid@example.com'), `joinRequests/${KID}`), request('ילד', 'kid@example.com')));
  });

  test('the admin sees the requests and adds the person in one write', async () => {
    await assertSucceeds(setDoc(doc(withGoogle(NEWCOMER, NEWCOMER_EMAIL), `joinRequests/${NEWCOMER}`), request()));
    await assertFails(getDocs(collection(as(KID), 'joinRequests')));
    const admin = as(ADMIN);
    await assertSucceeds(getDocs(collection(admin, 'joinRequests')));
    const batch = writeBatch(admin);
    batch.set(doc(admin, `members/${NEWCOMER}`), { name: 'דודה', email: NEWCOMER_EMAIL, color: '#81C784', role: 'member' });
    batch.delete(doc(admin, `joinRequests/${NEWCOMER}`));
    await assertSucceeds(batch.commit());
    await assertSucceeds(getDoc(doc(withGoogle(NEWCOMER, NEWCOMER_EMAIL), 'photos/kid-photo')));
  });
});

describe('pairing a TV', () => {
  test('an unpaired TV can only offer its own code', async () => {
    const tv = as(NEW_TV);
    await offerCode(NEW_TV);
    await assertSucceeds(getDoc(doc(tv, `tvs/${NEW_TV}`)));
    await assertFails(setDoc(doc(tv, `pairing/${PAIRED_TV}`), { code: CODE, createdAt: serverTimestamp() }));
    await assertFails(setDoc(doc(tv, `pairing/${NEW_TV}`), { code: 'short', createdAt: serverTimestamp() }));
    await assertFails(getDoc(doc(tv, 'photos/kid-photo')));
    await assertFails(getDoc(doc(tv, 'thumbs/kid-photo')));
    await assertFails(getDoc(doc(tv, 'family/config')));
    await assertFails(setDoc(doc(tv, `tvs/${NEW_TV}`), { name: 'אני', pairedBy: NEW_TV, pairedAt: serverTimestamp(), pairingCode: CODE }));
  });

  test('the admin pairs it with the code from its QR', async () => {
    await offerCode(NEW_TV);
    await assertSucceeds(pair(as(ADMIN), NEW_TV));
    await assertSucceeds(getDoc(doc(as(NEW_TV), 'photos/kid-photo')));
  });

  test('a wrong code, an old code or a non-admin fails', async () => {
    await offerCode(NEW_TV);
    await assertFails(pair(as(ADMIN), NEW_TV, 'Wrongcode0123456789x'));
    await assertFails(pair(as(KID), NEW_TV, CODE, KID));
    await assertFails(pair(as(ADMIN), 'tv-without-code'));
    await offerCode(NEW_TV, CODE, Timestamp.fromMillis(Date.now() - 20 * 60_000));
    await assertFails(pair(as(ADMIN), NEW_TV));
  });
});

describe('a paired TV', () => {
  test('reads photos, albums, members and the folder', async () => {
    const tv = as(PAIRED_TV);
    for (const path of ['family/config', `members/${KID}`, 'photos/kid-photo', 'thumbs/kid-photo', 'albums/trip']) {
      await assertSucceeds(getDoc(doc(tv, path)));
    }
    await assertSucceeds(getDocs(collection(tv, 'photos')));
  });

  test('writes its own state and lastSeen only', async () => {
    const tv = as(PAIRED_TV);
    const state = { currentPhotoId: 'kid-photo', albumId: null, playing: true, intervalSec: 10, order: 'random', updatedAt: serverTimestamp() };
    await assertSucceeds(setDoc(doc(tv, `tvs/${PAIRED_TV}/state/current`), state));
    await assertSucceeds(updateDoc(doc(tv, `tvs/${PAIRED_TV}`), { lastSeen: serverTimestamp() }));
    await assertFails(updateDoc(doc(tv, `tvs/${PAIRED_TV}`), { name: 'חדש' }));
    await assertFails(setDoc(doc(tv, `tvs/${PAIRED_TV}/state/other`), state));
    await env.withSecurityRulesDisabled((ctx) => setDoc(doc(ctx.firestore(), `tvs/${NEW_TV}`), { name: 'אחרת', pairedBy: ADMIN, pairedAt: Timestamp.now() }));
    await assertFails(setDoc(doc(tv, `tvs/${NEW_TV}/state/current`), state));
  });

  test('reads and deletes its own commands only', async () => {
    const tv = as(PAIRED_TV);
    await assertSucceeds(getDocs(collection(tv, `tvs/${PAIRED_TV}/commands`)));
    await assertSucceeds(deleteDoc(doc(tv, `tvs/${PAIRED_TV}/commands/c1`)));
    await assertFails(setDoc(doc(tv, `tvs/${PAIRED_TV}/commands/c9`), command(PAIRED_TV)));
    await env.withSecurityRulesDisabled((ctx) => setDoc(doc(ctx.firestore(), `tvs/${NEW_TV}`), { name: 'אחרת', pairedBy: ADMIN, pairedAt: Timestamp.now() }));
    await assertFails(getDocs(collection(tv, `tvs/${NEW_TV}/commands`)));
  });

  test('adds records for Drive files only, and never un-hides one', async () => {
    const tv = as(PAIRED_TV);
    await assertSucceeds(sendWithThumb(tv, 'from-computer', drivePhoto()));
    // As the TV app writes it: no sender, the dates from Drive.
    await assertSucceeds(setDoc(doc(tv, 'photos/from-computer-2'), {
      ...drivePhoto(), uploaderUid: null, takenAt: Timestamp.now(), uploadedAt: Timestamp.now(), width: 0, height: 0,
    }));
    await assertFails(setDoc(doc(tv, 'photos/hidden-at-once'), { ...drivePhoto(), hidden: true }));
    await assertFails(setDoc(doc(tv, 'photos/as-share'), sharedPhoto(PAIRED_TV)));
    await assertFails(setDoc(doc(tv, 'photos/kid-photo'), drivePhoto()));
    await assertFails(setDoc(doc(tv, 'photos/drive-photo'), drivePhoto()));
    await assertSucceeds(setDoc(doc(tv, 'photos/drive-photo'), { ...drivePhoto(), hidden: true }));
    await assertSucceeds(setDoc(doc(tv, 'albums/folder-album'), { name: 'מהמחשב', driveFolderId: 'sub', coverPhotoId: null, createdBy: PAIRED_TV }));
    await assertFails(deleteDoc(doc(tv, 'photos/drive-photo')));
  });

  test('writes thumbnails of Drive records only', async () => {
    const tv = as(PAIRED_TV);
    await assertSucceeds(setDoc(doc(tv, 'thumbs/drive-photo'), thumb()));
    await assertFails(setDoc(doc(tv, 'thumbs/kid-photo'), thumb()));
    await assertFails(setDoc(doc(tv, 'thumbs/no-record'), thumb()));
    await assertFails(deleteDoc(doc(tv, 'thumbs/drive-photo')));
  });
});

describe('the admin', () => {
  test('adds members and albums, renames and removes TVs', async () => {
    const db = as(ADMIN);
    await assertSucceeds(setDoc(doc(db, `members/${OUTSIDER}`), { name: 'סבתא', email: 'x@example.com', color: '#81C784', role: 'member' }));
    await assertSucceeds(setDoc(doc(db, 'albums/new'), { name: 'חגים', coverPhotoId: null, createdBy: ADMIN }));
    await assertSucceeds(updateDoc(doc(db, `tvs/${PAIRED_TV}`), { name: 'סלון גדול' }));
    await assertSucceeds(deleteDoc(doc(db, `tvs/${PAIRED_TV}`)));
    await assertSucceeds(deleteDoc(doc(db, 'photos/kid-photo')));
    await assertSucceeds(deleteDoc(doc(db, 'thumbs/kid-photo')));
  });

  test('cannot lock themselves out', async () => {
    const db = as(ADMIN);
    await assertFails(updateDoc(doc(db, `members/${ADMIN}`), { role: 'member' }));
    await assertFails(deleteDoc(doc(db, `members/${ADMIN}`)));
  });
});
