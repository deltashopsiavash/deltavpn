"""Update only this platform's public README block using optimistic file SHA."""
import base64,json,re,subprocess,sys,time
repo="deltacoms/deltavpn"
platform,v=sys.argv[1:]
assert platform in ("android","windows") and re.fullmatch(r"(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,3})",v)
def gh(*args,body=None):
    return subprocess.run(["gh","api",*args],input=body,text=True,capture_output=True,check=True).stdout
def fetch(path):
    return json.loads(gh(f"repos/{repo}/contents/{path}"))
def write(path,content,sha=None):
    payload={"message":f"Update official {platform} download {v}","content":base64.b64encode(content.encode()).decode(),"branch":"main"}
    if sha: payload["sha"]=sha
    gh("--method","PUT",f"repos/{repo}/contents/{path}","--input","-",body=json.dumps(payload))
def sem(s):return tuple(map(int,s.split(".")))
base=f"https://github.com/{repo}/releases/download/"
if platform=="windows":
    tag="windows-v"+v
    exe=f"{base}{tag}/DeltaVPN-Setup-{v}-x64.exe"
    zip=f"{base}{tag}/DeltaVPN-Windows-{v}-x64.zip"
    block=f"**نسخه {v} · Windows 10/11 x64**\n\n[⬇️ دانلود مستقیم فایل نصب EXE]({exe}) · [نسخه پرتابل ZIP]({zip}) · [SHA-256]({exe}.sha256)\n\n[اطلاعات انتشار](https://github.com/{repo}/releases/tag/{tag}) · فایل EXE فعلاً فاقد امضای Authenticode است."
else:
    apk=f"{base}v{v}/DeltaVPN-{v}-arm64.apk"
    block=f"**نسخه {v} · Android ARM64**\n\n[⬇️ دانلود مستقیم APK]({apk}) · [SHA-256]({apk}.sha256) · [سورس متناظر]({base}v{v}/DeltaVPN-source.tar.gz)\n\n[آخرین نسخه اندروید](https://github.com/{repo}/releases/latest)"
start=f"<!-- {platform}-download -->";end=f"<!-- /{platform}-download -->"
for i in range(5):
    old=fetch("README.md");readme=base64.b64decode(old["content"]).decode()
    assert readme.count(start)==1 and readme.count(end)==1
    before,rest=readme.split(start); previous,after=rest.split(end)
    match=re.search(r"نسخه (\d+\.\d+\.\d+)",previous)
    if match and sem(match[1])>sem(v):raise SystemExit("Refusing README downgrade")
    updated=before+start+"\n"+block+"\n"+end+after
    if updated==readme:break
    try:write("README.md",updated,old["sha"]);break
    except subprocess.CalledProcessError:
        if i==4:raise
        time.sleep(i+1)
if platform=="windows":
    path="windows-latest.json"
    data=json.dumps({"version":v,"tag":tag,"url":exe},indent=2)+"\n"
    for i in range(5):
        try:old=fetch(path)
        except subprocess.CalledProcessError:old=None
        if old:
            prior=json.loads(base64.b64decode(old["content"]))
            if sem(prior["version"])>sem(v):raise SystemExit("Refusing Windows downgrade")
            if base64.b64decode(old["content"]).decode()==data:break
        try:write(path,data,old["sha"] if old else None);break
        except subprocess.CalledProcessError:
            if i==4:raise
            time.sleep(i+1)
