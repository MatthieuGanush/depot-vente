// Dépôt-vente : rend l'appli installable et utilisable hors ligne.
// Nos fichiers : réseau d'abord (mises à jour immédiates), copie locale si pas de réseau.
// Bibliothèques jsdelivr (adresses versionnées) : copie locale d'abord.
const CACHE = "depot-vente-v2";
self.addEventListener("install", () => self.skipWaiting());
self.addEventListener("activate", (e) => {
  e.waitUntil(caches.keys().then((ks) => Promise.all(ks.filter((k) => k !== CACHE).map((k) => caches.delete(k)))).then(() => self.clients.claim()));
});
self.addEventListener("fetch", (e) => {
  const req = e.request;
  if (req.method !== "GET") return;
  const url = new URL(req.url);
  if (url.hostname === "cdn.jsdelivr.net") {
    e.respondWith(caches.open(CACHE).then(async (c) => (await c.match(req)) || fetch(req).then((r) => { if (r.ok) c.put(req, r.clone()); return r; })));
  } else if (url.origin === location.origin) {
    e.respondWith(fetch(req).then((r) => { if (r.ok) { const k = r.clone(); caches.open(CACHE).then((c) => c.put(req, k)); } return r; })
      .catch(() => caches.match(req, { ignoreSearch: true })));
  }
});
