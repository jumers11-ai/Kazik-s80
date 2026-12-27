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
sh('install -r app/build/outputs/apk/debug/app-debug.apk'); sh('shell pm grant com.kazik.diagvolvo android.permission.BLUETOOTH_CONNECT'); sh('logcat -c')
sh('shell am start -W -n com.kazik.diagvolvo/.ui.MainActivity'); time.sleep(6)
tap('btnConnect',wait=6)
def full(n): shot(n); texts(n)
tap('tabModules',live=True); tap('btnScan',wait=14); full('moduly')
tap('ECM',wait=2); full('ecm')
tap('Kody błędów',wait=4); full('ecm_kody')
tap('Skasuj kody'); tap('Tak',True,wait=4); texts('po_kasowaniu'); shot('kasowanie'); tap('OK',True)
back(); texts('wstecz_menu')
tap('Dane rzeczywiste',wait=2); full('ecm_live_pusto')
tap('Wykryj dane'); tap('Tak',True,wait=16); texts('wykryto'); tap('OK',True); full('ecm_live')
tap('Pokaż dane',wait=4); full('live_ecm')
back(); texts('powrot_z_live')
tap('btnModuleBack'); tap('Kodowanie',wait=2); full('ecm_kodowanie')
tap('Odczytaj i zmie',wait=2); sh('shell input text DA01'); tap('Odczytaj',True,wait=3); texts('did'); shot('did'); tap('Anuluj',True)
tap('btnModuleBack'); tap('Adaptacje',wait=2); full('ecm_adaptacje')
tap('Dodaj adapt',wait=2,scroll=2); full('dodaj'); tap('Anuluj',True,scroll=1)
tap('btnModuleBack'); tap('Testy elementów',wait=2); full('ecm_testy')
tap('Równość',scroll=2); shot('test_pytanie'); tap('Tak',True,wait=8); shot('test_trwa'); time.sleep(18); full('test_wynik'); tap('OK',True); texts('test_karta')
tap('btnModuleBack'); tap('Informacje',wait=2); full('ecm_info')
tap('btnModuleBack'); tap('btnModuleBack'); tap('CEM',wait=2); full('cem'); tap('Kodowanie',wait=2); tap('Konfiguracja',wait=4); texts('konf'); tap('OK',True)
tap('tabService',live=True); full('serwis'); tap('tabModules',live=True); texts('modul_pamieta')
tap('btnConnect',live=True,wait=4); full('rozlaczono')
back(); time.sleep(1); print('po wstecz:',sh('shell dumpsys activity activities | grep -m1 ResumedActivity'),file=out)
print(sh('logcat -d -s AndroidRuntime:E'),file=out); print('PID',sh('shell pidof com.kazik.diagvolvo'),file=out); out.close()
