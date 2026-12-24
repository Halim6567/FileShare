package com.fileshare.app;

/** অন্য ডিভাইসের ব্রাউজারে যে পেজ দেখা যায়। */
final class Pages {
    private static final String TOP = "<!doctype html><html lang=bn><meta charset=utf-8>"
            + "<meta name=viewport content='width=device-width,initial-scale=1'><title>FileShare</title><style>"
            + "body{font-family:sans-serif;max-width:560px;margin:auto;padding:16px;background:#f5f7fa;color:#1b1f24}"
            + ".card{background:#fff;border-radius:12px;padding:16px;margin-bottom:14px;box-shadow:0 1px 4px #0002}"
            + "button,.btn{background:#1565c0;color:#fff;border:0;border-radius:8px;padding:10px 16px;font-size:16px;text-decoration:none}"
            + "input{font-size:18px;padding:8px;max-width:100%}progress{width:100%}"
            + ".row{display:flex;gap:10px;align-items:center;justify-content:space-between;padding:8px 0;border-bottom:1px solid #eee}"
            + ".row span{word-break:break-all}</style><h2>FileShare</h2>";

    static String login(String error) {
        return TOP + "<div class=card><p>ফোনের স্ক্রিনে দেখানো PIN দিন</p>"
                + "<form method=post action=/login><input name=pin inputmode=numeric maxlength=6 autofocus required> "
                + "<button>ঢুকুন</button></form><p style=color:#c62828>" + error + "</p></div>";
    }

    static final String MAIN = TOP
            + "<div class=card><h3>ফাইল পাঠান</h3><input type=file id=pick multiple><p id=status></p>"
            + "<progress id=bar max=100 value=0 hidden></progress></div>"
            + "<div class=card><h3>ডাউনলোড করুন</h3><div id=list></div></div><script>\n"
            + "const $=id=>document.getElementById(id);\n"
            + "function size(n){if(n<0)return '';const u=['B','KB','MB','GB'];let i=0;while(n>=1024&&i<3){n/=1024;i++}return n.toFixed(i?1:0)+' '+u[i]}\n"
            + "let last='';\n"
            + "async function refresh(){try{const r=await fetch('/api/list');if(r.status==403){location.reload();return}\n"
            + "const t=await r.text();if(t===last)return;last=t;const box=$('list');box.textContent='';\n"
            + "const files=JSON.parse(t);if(!files.length)box.textContent='এখনো কোনো ফাইল শেয়ার করা হয়নি';\n"
            + "for(const f of files){const d=document.createElement('div');d.className='row';\n"
            + "const s=document.createElement('span');s.textContent=f.name+'  '+size(f.size);\n"
            + "const a=document.createElement('a');a.className='btn';a.textContent='নিন';a.href='/f/'+f.id;a.download=f.name;\n"
            + "d.append(s,a);box.append(d)}}catch(e){}}\n"
            + "function send(file,label){return new Promise(done=>{const x=new XMLHttpRequest();\n"
            + "x.open('PUT','/upload?name='+encodeURIComponent(file.name));\n"
            + "x.upload.onprogress=e=>{if(e.lengthComputable){const p=Math.floor(e.loaded*100/e.total);$('bar').value=p;$('status').textContent=label+' '+p+'%'}};\n"
            + "x.onload=()=>done(x.status==200);x.onerror=()=>done(false);x.send(file)})}\n"
            + "$('pick').onchange=async()=>{const files=[...$('pick').files];if(!files.length)return;$('pick').disabled=true;$('bar').hidden=false;\n"
            + "const failed=[];for(let i=0;i<files.length;i++){if(!await send(files[i],(i+1)+'/'+files.length+' '+files[i].name))failed.push(files[i].name)}\n"
            + "$('status').textContent=failed.length?'পাঠানো যায়নি: '+failed.join(', '):'সব ফাইল পাঠানো হয়েছে';\n"
            + "$('bar').hidden=true;$('pick').disabled=false;$('pick').value=''};\n"
            + "onbeforeunload=e=>{if($('pick').disabled)e.preventDefault()};\n"
            + "refresh();setInterval(refresh,3000);\n"
            + "</script>";
}
