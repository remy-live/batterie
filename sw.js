/* Hors connexion : la page et ses bibliothèques sont gardées en cache. La page elle-même est toujours
   redemandée au réseau d'abord, pour que les mises à jour arrivent ; le cache ne sert que sans réseau. */
const C="batterie-4.2",CORE=["./","index.html","manifest.webmanifest","icon-192.png","icon-512.png","alphaTab.min.js","pdf.min.js","pdf.worker.min.js"];
self.addEventListener("install",e=>{self.skipWaiting();e.waitUntil(caches.open(C).then(c=>c.addAll(CORE)).catch(()=>{}))});
self.addEventListener("activate",e=>e.waitUntil(caches.keys().then(k=>Promise.all(k.filter(x=>x!==C).map(x=>caches.delete(x)))).then(()=>self.clients.claim())));
self.addEventListener("fetch",e=>{
  const r=e.request,u=new URL(r.url);if(r.method!=="GET")return;
  const own=u.origin===location.origin,font=/fonts\.(googleapis|gstatic)\.com$/.test(u.hostname);
  if(!own&&!font)return;
  if(own&&/\.(apk)$|batterie\.html$/.test(u.pathname))return;                 // les téléchargements ne passent pas par le cache
  const put=res=>{if(res&&(res.ok||res.type==="opaque")){const cp=res.clone();caches.open(C).then(c=>c.put(r,cp))}return res};
  const page=r.mode==="navigate"||/\/(index\.html)?$/.test(u.pathname);
  // la page : réseau d'abord, mais pas plus de 3 s d'attente si une copie est en cache
  const slow=new Promise(ok=>setTimeout(()=>caches.match(r).then(x=>x||caches.match("index.html")).then(x=>x&&ok(x)),3000));
  e.respondWith(page?Promise.race([fetch(r).then(put),slow]).catch(()=>caches.match(r).then(x=>x||caches.match("index.html")))
                    :caches.match(r).then(x=>{const f=fetch(r).then(put).catch(()=>x);return x||f}));   // cache d'abord, mise à jour en arrière-plan
});
