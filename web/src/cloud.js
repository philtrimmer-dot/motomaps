// Cloud saving for planned rides: sign in with Google or an emailed link, and keep
// each rider's rides in Firestore under users/{uid}/rides/{rideId}.
// The browser copy (localStorage mm.trips) stays the working copy, so MotoMaps still
// works offline; this module keeps it and the cloud in step.
import { initializeApp } from 'firebase/app';
import {
  getAuth, onAuthStateChanged, GoogleAuthProvider, signInWithPopup, signOut,
  sendSignInLinkToEmail, isSignInWithEmailLink, signInWithEmailLink,
} from 'firebase/auth';
import {
  initializeFirestore, persistentLocalCache, persistentMultipleTabManager,
  collection, doc, setDoc, deleteDoc, onSnapshot,
} from 'firebase/firestore';

const EMAIL_KEY = 'mm.signInEmail';
const stamp = r => r.saved || r.created || 0;

// Rides are stored as one JSON string per document, so a field Firestore can't hold
// (an undefined value, a nested array) can never make a save fail.
const toDoc = r => ({ json: JSON.stringify(r), saved: stamp(r), name: String(r.name || '') });
const fromDoc = d => { try { return JSON.parse(d.json); } catch { return null; } };

/**
 * @param {object} o
 * @param {() => object[]} o.getTrips      current rides in this browser
 * @param {(t: object[]) => void} o.setLocal  write rides to this browser without syncing back
 * @param {() => void} o.onChange          redraw ride lists after a change from the cloud
 * @param {(s: string) => void} o.status   short status line for the account area
 * @param {(u: object|null) => void} o.onUser called when someone signs in or out
 */
export function initCloud(o) {
  const cfg = window.MM_FIREBASE;
  if (!cfg || !cfg.apiKey) return null;

  const app = initializeApp(cfg);
  const auth = getAuth(app);
  const db = initializeFirestore(app, { localCache: persistentLocalCache({ tabManager: persistentMultipleTabManager() }) });

  let uid = null, unsub = null, first = true;
  let pushed = new Map(); // id -> json last known to be in the cloud
  const syncedKey = () => `mm.synced.${uid}`;
  const loadSynced = () => { try { return new Set(JSON.parse(localStorage.getItem(syncedKey())) || []); } catch { return new Set(); } };
  const saveSynced = ids => { try { localStorage.setItem(syncedKey(), JSON.stringify([...ids])); } catch { /* storage full */ } };
  const ridesCol = () => collection(db, 'users', uid, 'rides');

  async function upload(r) {
    const j = JSON.stringify(r);
    pushed.set(r.id, j);
    try { await setDoc(doc(ridesCol(), r.id), toDoc(r)); }
    catch (e) { console.warn('cloud save failed', e); o.status('Couldn’t reach the cloud. Your rides are safe in this browser and will sync later.'); }
  }
  async function remove(id) {
    pushed.delete(id);
    try { await deleteDoc(doc(ridesCol(), id)); } catch (e) { console.warn('cloud delete failed', e); }
  }

  // First look at the cloud after signing in: combine it with this browser's rides.
  function merge(remote) {
    const synced = loadSynced(), out = [], ups = [];
    for (const r of o.getTrips()) {
      const c = remote.get(r.id);
      if (c) { if (stamp(r) > stamp(c)) { out.push(r); ups.push(r); } else out.push(c); remote.delete(r.id); }
      else if (synced.has(r.id)) { /* was in the cloud, deleted on another device */ }
      else { out.push(r); ups.push(r); } // made in this browser, first upload
    }
    for (const c of remote.values()) out.push(c);
    out.sort((a, b) => stamp(b) - stamp(a));
    pushed = new Map(out.map(r => [r.id, JSON.stringify(r)]));
    saveSynced(new Set(out.map(r => r.id)));
    o.setLocal(out); o.onChange();
    ups.forEach(upload);
    o.status(ups.length ? `Uploaded ${ups.length} ride${ups.length > 1 ? 's' : ''} to your account.` : 'Rides synced to your account.');
  }

  // Later changes from another device (or tab).
  function apply(snap) {
    let t = o.getTrips(), changed = false;
    for (const ch of snap.docChanges()) {
      if (ch.doc.metadata.hasPendingWrites) continue; // our own save echoing back
      const id = ch.doc.id;
      if (ch.type === 'removed') {
        if (t.some(r => r.id === id)) { t = t.filter(r => r.id !== id); changed = true; }
        pushed.delete(id);
      } else {
        const c = fromDoc(ch.doc.data()); if (!c) continue;
        const k = t.findIndex(r => r.id === id);
        if (k < 0) { t.unshift(c); changed = true; }
        else if (stamp(c) >= stamp(t[k]) && JSON.stringify(t[k]) !== JSON.stringify(c)) { t[k] = c; changed = true; }
        pushed.set(id, JSON.stringify(c));
      }
    }
    if (changed) { o.setLocal(t); o.onChange(); }
    saveSynced(new Set(pushed.keys()));
  }

  onAuthStateChanged(auth, u => {
    if (unsub) { unsub(); unsub = null; }
    uid = u ? u.uid : null; first = true; pushed = new Map();
    o.onUser(u);
    if (!u) return;
    o.status('Syncing your rides…');
    unsub = onSnapshot(ridesCol(), { includeMetadataChanges: false }, snap => {
      if (first) {
        first = false;
        const remote = new Map();
        snap.forEach(d => { const r = fromDoc(d.data()); if (r) remote.set(d.id, r); });
        merge(remote);
      } else apply(snap);
    }, e => { console.warn('cloud listen failed', e); o.status('Couldn’t reach the cloud. Your rides are safe in this browser.'); });
  });

  // Finish an emailed sign-in link when the rider comes back from their inbox.
  if (isSignInWithEmailLink(auth, location.href)) {
    let email = localStorage.getItem(EMAIL_KEY);
    if (!email) email = prompt('Confirm the email address you asked for the link with:') || '';
    if (email) {
      signInWithEmailLink(auth, email, location.href)
        .then(() => { localStorage.removeItem(EMAIL_KEY); history.replaceState(null, '', location.pathname + location.hash); })
        .catch(e => { console.warn(e); o.status('That sign-in link has expired or was already used. Ask for a new one.'); });
    }
  }

  return {
    // Called with the full ride list after every local save or delete.
    push(trips) {
      if (!uid || first) return;
      const ids = new Set();
      for (const r of trips) {
        if (!r.id) continue;
        ids.add(r.id);
        if (pushed.get(r.id) !== JSON.stringify(r)) upload(r);
      }
      for (const id of [...pushed.keys()]) if (!ids.has(id)) remove(id);
      saveSynced(new Set(pushed.keys()));
    },
    signInGoogle: () => signInWithPopup(auth, new GoogleAuthProvider()),
    async sendLink(email) {
      const url = location.origin + location.pathname;
      await sendSignInLinkToEmail(auth, email, { url, handleCodeInApp: true });
      localStorage.setItem(EMAIL_KEY, email);
    },
    // Signing out removes this account's rides from this browser (they stay in the
    // cloud), so the next person on a shared computer doesn't see them.
    async signOut() {
      const ids = new Set(pushed.keys());
      await signOut(auth);
      o.setLocal(o.getTrips().filter(r => !ids.has(r.id))); o.onChange();
    },
    get user() { return auth.currentUser; },
  };
}
