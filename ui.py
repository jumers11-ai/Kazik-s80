import subprocess as sp,time,re,os,html
os.makedirs('shots',exist_ok=True); n=[0]; out=open('shots/log.txt','w')
def sh(c): return sp.run('adb '+c,shell=True,capture_output=True,text=True).stdout
def shot(name): n[0]+=1; sp.run(f'adb exec-out screencap -p > shots/{n[0]:02d}_{name}.png',shell=True)
cache={}
def nodes():
    x=''
    for _ in range(2):
        sh('shell rm -f /sdcard/u.xml'); sh('shell uiautomator dump /sdcard/u.xml'); x=sh('shell cat /sdcard/u.xml')
        if '<node' in x: break
    r=[]
    for m in re.finditer(r'<node [^>]*>',x):
        t=html.unescape(re.search(r' text="([^"]*)"',m[0])[1]); b=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',m[0])[1])))
        c=re.search(r'resource-id="([^"]*)"',m[0])[1]; r.append((t,c,((b[0]+b[2])//2,(b[1]+b[3])//2)))
    for t,i,p in r:
        if i: cache[i.split('/')[-1]]=p
    return r
def tap(q,exact=False,wait=1.5,scroll=0,live=False):
    if live: p=cache[q]; sh(f'shell input tap {p[0]} {p[1]}'); time.sleep(wait); return
    for k in range(scroll+1):
        for t,i,p in nodes():
            if (t.lower()==q.lower() if exact else q.lower() in t.lower()) or i.endswith('/'+q):
                sh(f'shell input tap {p[0]} {p[1]}'); time.sleep(wait); return True
        if k<scroll: sh('shell input swipe 500 1600 500 900 400'); time.sleep(.7)
    print('BRAK',q,file=out,flush=True); return False
def texts(tag): print('==',tag,[t for t,_,_ in nodes() if t],file=out,flush=True)
back=lambda:(sh('shell input keyevent 4'),time.sleep(1))
sh('install -r app/build/outputs/apk/debug/app-debug.apk'); sh('shell pm grant com.kazik.diagvolvo android.permission.BLUETOOTH_CONNECT'); sh('logcat -c'); 
sh('shell am start -W -n com.kazik.diagvolvo/.ui.MainActivity'); time.sleep(6)
shot('start'); tap('btnConnect',wait=5)
shot('live')
tap('tabConsole',live=True); tap('btnMenu'); tap('Więcej danych live'); shot('menu'); tap('Wykryj dane'); tap('Tak',True,wait=14); shot('wykryto'); texts('wykryto'); tap('OK',True)
tap('btnMenu'); tap('Więcej danych live'); tap('Szukaj'); tap('D000',wait=2); shot('hunt'); time.sleep(45); texts('hunt'); shot('hunt2'); tap('D010:'); shot('wzor'); tap('Dodaj',True,wait=2)
tap('tabLive',live=True,wait=5); [ (sh('shell input swipe 500 1800 500 600 300'),time.sleep(1)) for _ in range(5)]; time.sleep(2); shot('live_extra')
tap('btnRecord',live=True,wait=8); tap('btnRecord',live=True,wait=2); tap('Analiza przejazdu'); texts('analiza'); tap('OK',True)
tap('tabService',live=True); tap('Raport zdrowia',wait=8); shot('zdrowie'); texts('zdrowie'); tap('OK',True); tap('Konfiguracja auta',wait=4); shot('konf'); texts('konf'); tap('OK',True)
tap('tabLive',live=True)
tap('btnConnect',live=True,wait=4); shot('rozlaczono')
print(sh('logcat -d -s AndroidRuntime:E'),file=out); print('PID',sh('shell pidof com.kazik.diagvolvo'),file=out); out.close()
