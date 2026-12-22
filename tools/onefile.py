#!/usr/bin/env python3
"""Fabrique batterie.html : l'appli entière dans un seul fichier, utilisable hors connexion.
Les bibliothèques (lecture Guitar Pro, PDF) et les polices sont incluses dans le fichier.
Usage : python3 tools/onefile.py   (depuis la racine du dépôt)"""
import base64,re,os,urllib.request
R=os.path.dirname(os.path.dirname(os.path.abspath(__file__)));F=os.path.join(R,'tools','fonts')
s=open(os.path.join(R,'index.html'),encoding='utf-8').read()
# polices : les blocs « latin » de la feuille Google, fichiers woff2 gardés dans tools/fonts
css=open(os.path.join(F,'google.css'),encoding='utf-8').read();out=[]
for m in re.finditer(r'/\* latin \*/\s*(@font-face\s*\{[^}]*\})',css):
    blk=m.group(1);url=re.search(r'url\((https://[^)]+)\)',blk).group(1);fn=os.path.join(F,url.rsplit('/',1)[1])
    if not os.path.exists(fn):urllib.request.urlretrieve(url,fn)
    out.append(blk.replace(url,'data:font/woff2;base64,'+base64.b64encode(open(fn,'rb').read()).decode()))
s,n=re.subn(r'<link rel="preconnect" href="https://fonts.googleapis.com">\s*<link href="https://fonts.googleapis.com[^>]*>','<style>'+''.join(out)+'</style>',s)
assert n==1 and out
emb=''
for lib in ['alphaTab.min.js','pdf.min.js','pdf.worker.min.js']:
    emb+='<script type="application/octet-stream" id="emb-%s">%s</script>\n'%(lib,base64.b64encode(open(os.path.join(R,lib),'rb').read()).decode())
i=s.rindex('</body>');s=s[:i]+emb+s[i:]
open(os.path.join(R,'batterie.html'),'w',encoding='utf-8').write(s)
print('batterie.html',round(len(s.encode())/1e6,2),'Mo ·',len(out),'polices')
