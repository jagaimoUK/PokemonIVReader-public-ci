import argparse, array, math, re, subprocess, time, xml.etree.ElementTree as ET
from pathlib import Path
P="io.local.battlesyncprobe"
p=argparse.ArgumentParser()
p.add_argument("adb");p.add_argument("port");p.add_argument("serial");p.add_argument("ffmpeg");p.add_argument("output")
a=p.parse_args()
if a.serial != "emulator-5590":
 raise SystemExit("Refusing to use anything except the disposable probe emulator")
base=[a.adb,"-P",a.port,"-s",a.serial]
out=Path(a.output)
def adb(*rest,check=True):
 return subprocess.run(base+list(rest),capture_output=True,check=check,timeout=25)
def remote(*cmd):return adb("shell",*cmd).stdout.decode(errors="replace")
def nodes():
 adb("shell","uiautomator","dump","/sdcard/owned162-sync-ui.xml",check=False)
 raw=adb("exec-out","cat","/sdcard/owned162-sync-ui.xml",check=False).stdout
 try:return ET.fromstring(raw).iter("node")
 except ET.ParseError:return []
def tap(n):
 groups=[int(a) for a in re.findall(r"\d+",n.get("bounds",""))]
 if len(groups)==4: remote("input","tap",str((groups[0]+groups[2])//2),str((groups[1]+groups[3])//2))
def click_exact(hierarchy, choices, allow_id=False):
 for node in hierarchy:
  label=node.get("text","").strip()
  rid=node.get("resource-id","")
  if label in choices or (allow_id and any(rid.endswith(x) for x in choices)):
   tap(node);return label or rid.split("/")[-1]
def consent_ui():
 state="start"
 for _ in range(16):
  time.sleep(.6)
  tree=list(nodes())
  if state=="start":
   hit=click_exact(tree,{"Start sync capture"})
   if hit:
    print("fixture_start_action",flush=True);state="consent"
   continue
  hit=click_exact(tree,{"While using the app","許可","アプリの使用時のみ","permission_allow_foreground_only_button"},True)
  if hit:print("fixture_audio_consent",flush=True);continue
  msg=" ".join(n.get("text","") for n in tree).lower()
  projection="recording or casting" in msg or "share your screen" in msg or "画面の共有" in msg or "画面を録画" in msg
  if projection:
   hit=click_exact(tree,{"Start now","開始","今すぐ開始","Share","共有"})
   if hit: print("fixture_projection_consent",flush=True);return
   hit=click_exact(tree,{"A single app","Share a single app","1 つのアプリ","単一のアプリ"})
   if hit:
    choice=list(nodes())
    hit=click_exact(choice,{"Entire screen","Share entire screen","画面全体","画面全体を共有"})
    if hit: print("sandbox_screen_only",flush=True);continue
  if "select an app" in msg or "choose an app" in msg or "アプリを選択" in msg:
   hit=click_exact(tree,{"Battle Sync Test"})
   if hit: print("fixture_app_only",flush=True);return
  trace=adb("shell","run-as",P,"cat","files/probe.csv",check=False).stdout
  if b"video_start" in trace:return
 print("isolated_ui_labels", list({n.get("text","")[:60] for n in nodes() if n.get("text","")})[:12],flush=True)
 raise RuntimeError("fixture screen consent not completed")

def read_trace(mode):
 order={}
 for ln in (out/f"{mode}.csv").read_text().splitlines():
  k,_,v=ln.partition(",")
  if v.lstrip("-").isdigit():order.setdefault(k,[]).append(int(v))
 return order
def measure(mode):
 t=read_trace(mode)
 raw=array.array("h");raw.frombytes((out/f"{mode}.pcm").read_bytes())
 if not raw: raise RuntimeError("no captured audio")
 peak=max(map(abs,raw))
 if peak<30: raise RuntimeError("captured playback had no digital tone")
 amp=max(20,int(peak*.20))
 tones=[]
 high=False
 for j in range(0,len(raw)-239,240):
  now=max(abs(s) for s in raw[j:j+240])>=amp
  if now and not high: tones.append(j/48000)
  high=now
 args=[a.ffmpeg,"-hide_banner","-loglevel","error","-i",str(out/f"{mode}.mp4"),"-vf",
       "crop=100:150:130:250,signalstats,metadata=print:key=lavfi.signalstats.YAVG:file=-","-an","-f","null","-"]
 v=subprocess.run(args,capture_output=True,text=True,check=True,timeout=60).stdout
 flashes=[];high=False;pts=0.0
 for line in v.splitlines():
  if "pts_time:" in line: pts=float(line.split("pts_time:")[1].split()[0])
  if "lavfi.signalstats.YAVG=" in line:
   now=float(line.split("=")[-1])>120
   if now and not high: flashes.append(pts)
   high=now
 reference=t.get("audio_origin_ns",[])
 if not reference: raise RuntimeError("Android did not provide a device audio timestamp")
 audio_ns=int(sorted(reference)[len(reference)//2]); video_ns=t["video_start_return_ns"][0]
 codec_us=t.get("first_codec_pts_us",[0])[0]
 if codec_us and abs(codec_us*1000-video_ns)<2_000_000_000:video_ns=codec_us*1000
 if len(tones)!=6 or len(flashes)!=6:
  print(mode,"missed-event-count",len(tones),len(flashes),"peak",peak,flush=True)
  raise RuntimeError("Synthetic playback and video pulse counts do not match")
 delta=[round(1000*(flashes[i]-tones[i])+(video_ns-audio_ns)/1e6,2) for i in range(6)]
 origin_span=(max(reference)-min(reference))/1e6
 print(mode,"matched",len(delta),"offset_visual_minus_audio_ms",delta,"max_abs_ms",max(map(abs,delta)),
       "audio_origin_variation_ms",round(origin_span,2),"first_codec_pts_us",codec_us,
       "start_call_span_ms",round((t["video_start_return_ns"][0]-t["video_start_before_ns"][0])/1e6,2),flush=True)
 if not codec_us or abs(codec_us*1000-t["video_start_return_ns"][0])>2_000_000_000:
  raise RuntimeError("Verified codec PTS not available")
 if max(map(abs,delta)) > 150 or origin_span > 20:
  raise RuntimeError("Ground-truth pulse offset or audio clock drift exceeded trial limit")

try:
 for mode in ("codec",):
  adb("shell","am","force-stop",P,check=False)
  for f in ("probe.csv","probe.mp4","probe.pcm"): adb("shell","run-as",P,"rm","-f","files/"+f,check=False)
  adb("shell","am","start","-n",P+"/.ProbeActivity","--ez","codec",str(mode=="codec").lower())
  consent_ui()
  end=time.monotonic()+40
  while time.monotonic()<end:
   result=adb("shell","run-as",P,"cat","files/probe.csv",check=False).stdout
   if b"finished,1" in result:break
   time.sleep(2)
  else: raise RuntimeError("fixture recorder never finished")
  for ext in ("csv","mp4","pcm"):
   data=adb("exec-out","run-as",P,"cat","files/probe."+ext).stdout
   (out/f"{mode}.{ext}").write_bytes(data)
  print(mode,"files",[ (out/f"{mode}.{ext}").stat().st_size for ext in ("mp4","pcm")],flush=True)
  measure(mode)
finally:
 for f in ("probe.csv","probe.mp4","probe.pcm"): adb("shell","run-as",P,"rm","-f","files/"+f,check=False)
 adb("shell","rm","-f","/sdcard/owned162-sync-ui.xml",check=False)
