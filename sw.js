/* Hors connexion : la page et ses bibliothèques sont gardées en cache. La page elle-même est toujours
   redemandée au réseau d'abord, pour que les mises à jour arrivent ; le cache ne sert que sans réseau. */
const C="batterie-v1",CORE=["./","index.html","manifest.webmanifest","icon-192.png","icon-512.png"];
self.addEventListener("install",e=>{self.skipWaiting();e.waitUntil(caches.open(C).then(c=>c.addAll(CORE)).catch(()=>{}))});
self.addEventListener("activate",e=>e.waitUntil(caches.keys().then(k=>Promise.all(k.filter(x=>x!==C).map(x=>caches.delete(x)))).then(()=>self.clients.claim())));
self.addEventListener("fetch",e=>{
  const r=e.request,u=new URL(r.url);if(r.method!=="GET")return;
  const own=u.origin===location.origin,font=/fonts\.(googleapis|gstatic)\.com$/.test(u.hostname);
  if(!own&&!font)return;
  if(own&&/\.(apk)$|batterie\.html$/.test(u.pathname))return;                 // les téléchargements ne passent pas par le cache
  const put=res=>{if(res&&(res.ok||res.type==="opaque")){const cp=res.clone();caches.open(C).then(c=>c.put(r,cp))}return res};
  const page=r.mode==="navigate"||/\/(index\.html)?$/.test(u.pathname);
  e.respondWith(page?fetch(r).then(put).catch(()=>caches.match(r).then(x=>x||caches.match("index.html")))
                    :caches.match(r).then(x=>x||fetch(r).then(put)));
});
