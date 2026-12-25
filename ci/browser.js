// A real Chrome: open the page like a phone, tap the send button, pick files.
// usage: node browser.js <url> <screenshot.png> <file>...
const { spawn } = require('child_process');
const fs = require('fs'), os = require('os'), path = require('path');
const [url, shot, ...files] = process.argv.slice(2);
const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'chr-'));
const chrome = spawn('google-chrome', ['--headless=new', '--no-sandbox', '--disable-gpu',
  '--remote-debugging-port=9333', '--user-data-dir=' + profile, 'about:blank'], { stdio: 'ignore' });
const sleep = ms => new Promise(r => setTimeout(r, ms));
(async () => {
  let page;
  for (let i = 0; i < 300 && !page; i++) {
    await sleep(200);
    try { page = (await (await fetch('http://127.0.0.1:9333/json')).json()).find(t => t.type === 'page'); } catch {}
  }
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise(r => ws.onopen = r);
  let n = 0; const waiting = {}, events = {};
  ws.onmessage = m => {
    const d = JSON.parse(m.data);
    if (d.id) return waiting[d.id] && waiting[d.id](d);
    events[d.method] = d.params;
    // "Leave site?" while files are still waiting: note it and leave
    if (d.method === 'Page.javascriptDialogOpening') send('Page.handleJavaScriptDialog', { accept: true });
  };
  const send = (method, params = {}) => new Promise(r => { waiting[++n] = d => r(d.result); ws.send(JSON.stringify({ id: n, method, params })); });
  const run = async e => (await send('Runtime.evaluate', { expression: e, returnByValue: true })).result.value;
  await send('Page.enable'); await send('DOM.enable');
  await send('Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 2, mobile: true });
  await send('Emulation.setTouchEmulationEnabled', { enabled: true });
  await send('Page.setInterceptFileChooserDialog', { enabled: true });
  await send('Page.navigate', { url });
  await sleep(2500);
  // tap the middle of the send button, as a finger would
  const [x, y] = await run("(()=>{const r=document.getElementById('drop').getBoundingClientRect();return [r.x+r.width/2,r.y+r.height/2]})()");
  await send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x, y }] });
  await send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
  await sleep(1000);
  const chooser = events['Page.fileChooserOpened'];
  console.log((chooser ? 'PASS' : 'FAIL') + ' tapping the button opens the file picker' + (chooser ? ' (' + chooser.mode + ')' : ''));
  const node = chooser ? { backendNodeId: chooser.backendNodeId }
    : { nodeId: (await send('DOM.querySelector', { nodeId: (await send('DOM.getDocument')).root.nodeId, selector: '#pick' })).nodeId };
  await send('DOM.setFileInputFiles', { files: files.map(f => path.resolve(f)), ...node });
  await sleep(1200);
  const early = await run("document.getElementById('status').textContent");
  console.log((/^Waiting for the phone/.test(early) ? 'PASS' : 'FAIL') + ' before the phone answers: ' + early);
  if (process.env.EARLY) fs.writeFileSync(process.env.EARLY, Buffer.from((await send('Page.captureScreenshot')).data, 'base64'));
  if (process.env.RECV) console.log((fs.readdirSync(process.env.RECV).length ? 'FAIL' : 'PASS') + ' nothing saved while waiting');
  let status = '';
  for (let i = 0; i < 900; i++) {
    await sleep(500);
    status = await run("document.getElementById('status').textContent");
    if (new RegExp(process.env.WANT || 'sent|not reach').test(status)) break;
  }
  console.log((/^\d+ files? sent/.test(status) ? 'PASS' : 'FAIL') + ' page says: ' + status);
  console.log('rows: ' + await run("[...document.querySelectorAll('#sent .row')].map(r=>r.innerText.replace(/\\n/g,' | ')).join(' // ')"));
  // leaving the page withdraws what was not sent yet
  if (process.env.OFFERS) {
    await run("offer([new File(['abc'],'wait-left.txt')])");
    await sleep(700);
    const before = fs.readFileSync(process.env.OFFERS, 'utf8').includes('wait-left.txt');
    fs.writeFileSync(shot, Buffer.from((await send('Page.captureScreenshot')).data, 'base64'));
    await send('Page.navigate', { url: 'about:blank' });
    await sleep(1000);
    const after = fs.readFileSync(process.env.OFFERS, 'utf8').includes('wait-left.txt');
    console.log((events['Page.javascriptDialogOpening']?.type === 'beforeunload' ? 'PASS' : 'FAIL') + ' warns before leaving with a file waiting');
    console.log((before && !after ? 'PASS' : 'FAIL') + ' closing the page removes the waiting file');
    ws.close(); chrome.kill(); process.exit(0);
  }
  fs.writeFileSync(shot, Buffer.from((await send('Page.captureScreenshot')).data, 'base64'));
  ws.close(); chrome.kill(); process.exit(0);
})().catch(e => { console.log('FAIL browser test: ' + e.message); chrome.kill(); process.exit(1); });
