package com.fileshare.app;

/** The page shown in the other device's browser. */
final class Pages {
    private static final String CROWN = "<svg viewBox='0 0 48 48' width=56 height=56 fill='#d4af37' aria-hidden=true>"
            + "<path d='M8 33L5 14l11 8 8-13 8 13 11-8-3 19zM9 36h30v4H9z'/><circle cx=5 cy=13 r=2.5 />"
            + "<circle cx=24 cy=7.5 r=2.5 /><circle cx=43 cy=13 r=2.5 /></svg>";

    private static final String TOP = "<!doctype html><html lang=en><meta charset=utf-8>"
            + "<meta name=viewport content='width=device-width,initial-scale=1'><meta name=theme-color content='#1e1757'>"
            + "<title>FileShare</title><style>"
            + "@font-face{font-family:Title;src:url(/font/title)}@font-face{font-family:Body;src:url(/font/body)}"
            + "*{box-sizing:border-box}html{background:#080b1f}"
            + "body{margin:0 auto;max-width:560px;min-height:100vh;padding:24px 18px;color:#f7f1df;font:18px/1.4 Body,Georgia,serif;"
            + "background:linear-gradient(#1e1757,#080b1f 80%)}"
            + "header{text-align:center}h1{font:34px Title,Georgia,serif;letter-spacing:.14em;color:#f5df94;margin:4px 0}"
            + "h2{font:15px Title,Georgia,serif;letter-spacing:.12em;color:#d4af37;margin:0 0 12px}"
            + ".muted{color:#a9a7c6;font-size:15px;margin:4px 0}[hidden]{display:none!important}"
            + ".card{background:#151a42cc;border:1px solid #d4af3766;border-radius:20px;padding:20px;margin-top:18px}"
            + "button,.btn{font:14px Title,Georgia,serif;letter-spacing:.08em;color:#080b1f;border:0;border-radius:30px;"
            + "padding:12px 20px;text-decoration:none;cursor:pointer;background:linear-gradient(90deg,#b08a24,#f5df94,#d4af37)}"
            + ".drop{display:block;text-align:center;border:1.5px dashed #d4af37;border-radius:16px;padding:26px 14px;background:#d4af371f;cursor:pointer}"
            + ".drop b{display:block;font:17px Title,Georgia,serif;letter-spacing:.08em;color:#f5df94}"
            + ".drop input{position:absolute;opacity:0;width:1px;height:1px}.drop:focus-within,.drop.over{outline:2px solid #f5df94}"
            + "progress{width:100%;height:8px;accent-color:#d4af37}"
            + ".row{display:flex;gap:14px;align-items:center;padding:12px 0;border-top:1px solid #d4af3733}"
            + ".badge{flex:none;width:46px;height:46px;border-radius:12px;border:1px solid #d4af3766;background:#d4af371f;"
            + "display:grid;place-items:center;font:11px Title,Georgia,serif;color:#f5df94}"
            + ".info{flex:1;min-width:0;overflow-wrap:anywhere}"
            + "input[name=pin]{width:100%;text-align:center;font:32px Title,Georgia,serif;letter-spacing:.3em;color:#f5df94;"
            + "background:#080b1f;border:1px solid #d4af37;border-radius:14px;padding:12px;margin:12px 0}"
            + "form button{width:100%;font-size:16px}"
            + "</style><header>" + CROWN + "<h1>FileShare</h1><p class=muted>Private transfer &#9670; No internet needed</p></header>";

    static String login(String error) {
        return TOP + "<form class=card method=post action=/login><h2>Enter PIN</h2>"
                + "<p class=muted>Type the 6-digit PIN shown on the phone.</p>"
                + "<input name=pin inputmode=numeric maxlength=6 autocomplete=off aria-label=PIN autofocus required>"
                + "<button>Unlock</button><p role=alert style=color:#ffb4c0>" + error + "</p></form>";
    }

    static final String MAIN = TOP
            + "<div class=card><h2>Send Files</h2><label class=drop id=drop><b>Choose Files</b>"
            + "<span class=muted>Photos, videos, music, documents and more</span><input type=file id=pick multiple></label>"
            + "<progress id=bar max=100 value=0 hidden></progress><p class=muted id=status role=status></p></div>"
            + "<div class=card><h2>Download Files</h2><div id=list></div></div><script>\n"
            + "const $=id=>document.getElementById(id);\n"
            + "function el(tag,cls,text){const e=document.createElement(tag);e.className=cls;e.textContent=text;return e}\n"
            + "function size(n){if(n<0)return '';const u=['B','KB','MB','GB'];let i=0;while(n>=1024&&i<3){n/=1024;i++}return n.toFixed(i?1:0)+' '+u[i]}\n"
            + "let last='',busy=false;\n"
            + "async function refresh(){try{const r=await fetch('/api/list');if(r.status==403){location.reload();return}\n"
            + "const t=await r.text();if(t===last)return;last=t;const box=$('list');box.textContent='';\n"
            + "const files=JSON.parse(t);if(!files.length)box.append(el('p','muted','Nothing has been shared yet.'));\n"
            + "for(const f of files){const x=f.name.includes('.')?f.name.split('.').pop().toUpperCase():'';\n"
            + "const d=el('div','row',''),info=el('div','info',f.name),a=el('a','btn','Download');\n"
            + "info.append(el('div','muted',size(f.size)));a.href='/f/'+f.id;a.download=f.name;\n"
            + "d.append(el('div','badge',x&&x.length<=4?x:'FILE'),info,a);box.append(d)}}catch(e){}}\n"
            + "function send(file,label){return new Promise(done=>{const x=new XMLHttpRequest();\n"
            + "x.open('PUT','/upload?name='+encodeURIComponent(file.name));\n"
            + "x.upload.onprogress=e=>{if(e.lengthComputable){const p=Math.floor(e.loaded*100/e.total);$('bar').value=p;$('status').textContent=label+'  '+p+'%'}};\n"
            + "x.onload=()=>done(x.status==200);x.onerror=()=>done(false);x.send(file)})}\n"
            + "async function sendAll(files){if(busy||!files.length)return;busy=true;$('pick').disabled=true;$('bar').hidden=false;\n"
            + "const failed=[];for(let i=0;i<files.length;i++){if(!await send(files[i],(i+1)+'/'+files.length+'  '+files[i].name))failed.push(files[i].name)}\n"
            + "$('status').textContent=failed.length?'Could not send: '+failed.join(', '):'All files sent.';\n"
            + "$('bar').hidden=true;busy=false;$('pick').disabled=false;$('pick').value=''}\n"
            + "$('pick').onchange=()=>sendAll([...$('pick').files]);\n"
            + "const drop=$('drop');drop.ondragover=e=>{e.preventDefault();drop.classList.add('over')};\n"
            + "drop.ondragleave=()=>drop.classList.remove('over');\n"
            + "drop.ondrop=e=>{e.preventDefault();drop.classList.remove('over');sendAll([...e.dataTransfer.files])};\n"
            + "onbeforeunload=e=>{if(busy)e.preventDefault()};\n"
            + "refresh();setInterval(refresh,3000);\n"
            + "</script>";
}
