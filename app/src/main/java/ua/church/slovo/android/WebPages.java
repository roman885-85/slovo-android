package ua.church.slovo.android;

/// Сторінки, які віддає сервер програми. Без бібліотек і без інтернету
/// (крім програвача YouTube — його дає сам YouTube).
final class WebPages {

    private WebPages() { }

    /// Сторінка зали: два шари кадрів з ефектом переходу, шар відео, шар YouTube,
    /// наближення й указка. Стан бере довгим опитуванням `/state` — зміна в залі
    /// доходить за частки секунди.
    ///
    /// `keyed` — без фону: сторінка прозора (джерело «Браузер» в OBS чи vMix кладе текст
    /// просто на відео), кадри — прозорі PNG. `forced` — вибрано адресою («?bg=0» чи «?bg=1»):
    /// тоді перемикач «Сторінка зали без фону» цієї сторінки не стосується.
    static String hall(boolean keyed, boolean forced) {
        String back = keyed ? "transparent" : "#000";
        return "<!doctype html><html><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<title>" + W.t("Слово — зал") + "</title><style>"
            + "html,body{margin:0;height:100%;background:" + back + ";overflow:hidden;cursor:none}"
            + "#box{position:absolute;overflow:hidden;background:" + back + "}"
            + "#st{position:absolute;left:0;top:0;width:100%;height:100%;transform-origin:0 0;transition:transform 280ms ease-out}"
            + ".l{position:absolute;left:0;top:0;width:100%;height:100%;object-fit:contain;background:" + back + "}"
            + "img.l{opacity:0}#v,#y{display:none}#y iframe{width:100%;height:100%;border:0}"
            + "#p{position:absolute;display:none;border-radius:50%;border:2px solid #fff;transform:translate(-50%,-50%);pointer-events:none;z-index:10}"
            + "#s{position:absolute;right:2vw;bottom:2vh;font:3vh sans-serif;color:#fff;background:rgba(0,0,0,.6);"
            + "padding:1vh 2vh;border-radius:1vh;display:none;cursor:pointer;z-index:11}"
            + "#c{z-index:6;opacity:1;background:transparent;display:none}"
            + "#h{position:absolute;left:50%;top:3vh;transform:translateX(-50%);font:2.6vh sans-serif;color:#fff;background:rgba(0,0,0,.65);"
            + "padding:1.2vh 2.4vh;border-radius:1.2vh;z-index:12;transition:opacity .6s;cursor:pointer;white-space:nowrap}"
            // Без фону сторінку беруть у програму трансляції — підказки й кнопка звуку в кадр не потрапляють.
            + (keyed ? "#h,#s{display:none!important}" : "")
            + "</style></head><body><div id=\"box\"><div id=\"st\">"
            + "<video id=\"v\" class=\"l\" playsinline muted></video><div id=\"y\" class=\"l\"></div>"
            + "<img id=\"a\" class=\"l\"><img id=\"b\" class=\"l\"><img id=\"c\" class=\"l\"></div><div id=\"p\"></div></div>"
            + "<audio id=\"au\"></audio>"
            + "<div id=\"s\">&#128264; " + W.t("Увімкнути звук") + "</div>"
            + "<div id=\"h\">" + W.t("Натисніть — на весь екран і зі звуком") + "</div>"
            + "<script>\n"
            + "var K=" + keyed + ",F=" + forced + ";\n"
            + "var seq='',box=document.getElementById('box'),st=document.getElementById('st'),ptr=document.getElementById('p'),"
            + "cur=document.getElementById('a'),old=document.getElementById('b'),v=document.getElementById('v'),"
            + "y=document.getElementById('y'),snd=document.getElementById('s'),yt=null,ytId='',ytWant=null,last=null,"
            + "sound=/sound=1/.test(location.search),cap=document.getElementById('c'),au=document.getElementById('au'),hint=document.getElementById('h');\n"
            // Сторінку відкрито за числовою адресою (192.168…): YouTube відмовляє багатьом роликам (помилка 150) вбудованим на
            // сторінці з IP-адресою, а з іменем хоста — ні. Тоді програвач живе в рамці з адреси «192-168-….nip.io» (та сама
            // програма, ім'я лише розв'язується в той самий IP), а ми шлемо йому стан повідомленнями.
            + "var BR=/^\\d+(\\.\\d+){3}$/.test(location.hostname),yf=null,yfOk=false;\n"
            + "function ytPost(){if(yf&&yfOk)try{yf.contentWindow.postMessage({slovoYt:1,t:ytWant,sound:sound},'*');}catch(e){}}\n"
            + "addEventListener('message',function(e){if(yf&&e.source===yf.contentWindow&&e.data&&e.data.slovoYtReady){yfOk=true;ytPost();}});\n"
            + "setTimeout(function(){hint.style.opacity=0;},7000);\n"
            // Кадр 16:9 посередині вікна: частки указки й наближення рахуються від нього, а не від вікна.
            + "function fit(){var W=innerWidth,H=innerHeight,w=Math.min(W,H*16/9),h=w*9/16;box.style.width=w+'px';box.style.height=h+'px';"
            + "box.style.left=(W-w)/2+'px';box.style.top=(H-h)/2+'px';if(last)focus(last);}\n"
            + "onresize=fit;fit();\n"
            + "function focus(s){var w=box.clientWidth,h=box.clientHeight,z=s.zoom?s.zoom.z:1;"
            + "st.style.transform=z>1.001?'translate('+(w/2-s.zoom.x*w*z)+'px,'+(h/2-s.zoom.y*h*z)+'px) scale('+z+')':'none';"
            + "var p=s.pointer;if(!p){ptr.style.display='none';return;}var d=h*(p.size==1?.028:p.size==3?.068:.044);"
            + "ptr.style.display='block';ptr.style.width=ptr.style.height=d+'px';ptr.style.left=p.x*100+'%';ptr.style.top=p.y*100+'%';"
            + "ptr.style.background=p.color;ptr.style.boxShadow='0 0 0 '+d*.55+'px '+p.color+'55';}\n"
            + "function unmute(){sound=true;v.muted=false;au.muted=false;snd.style.display='none';hint.style.opacity=0;if(yt&&yt.unMute)yt.unMute();ytPost();"
            + "if(last)audio(last);var d=document.documentElement,f=d.requestFullscreen||d.webkitRequestFullscreen;"
            + "if(f&&!document.fullscreenElement&&!document.webkitFullscreenElement){try{var r=f.call(d);if(r&&r.catch)r.catch(function(){});}catch(e){}}}\n"
            + "snd.onclick=unmute;document.body.onclick=unmute;onkeydown=function(e){if(e.keyCode==13||e.keyCode==32)unmute();};\n"
            + "function audio(s){var m=s.audio;if(!m){if(!au.paused)au.pause();return;}"
            + "if(au.dataset.src!==m.src){au.dataset.src=m.src;au.src=m.src;au.muted=!sound;if(!sound)snd.style.display='block';}"
            + "if(Math.abs(au.currentTime-m.pos)>1.5){try{au.currentTime=m.pos;}catch(e){}}"
            + "if(m.playing){var p=au.play();if(p&&p.catch)p.catch(function(){});}else au.pause();}\n"
            + "function caption(s){if(!s.cap){cap.style.display='none';cap.dataset.k='';return;}var k=s.cap+'x'+(innerWidth>1400?1920:1280);"
            + "if(cap.dataset.k===k)return;cap.dataset.k=k;var n=new Image();n.onload=function(){if(cap.dataset.k===k){cap.src=n.src;cap.style.display='block';}};"
            + "n.src='/caption.png?seq='+s.cap+'&w='+(innerWidth>1400?1920:1280);}\n"
            + "function place(e,tr,op,ms){e.style.transition=ms?('opacity '+ms+'ms ease-out,transform '+ms+'ms ease-out,clip-path '+ms+'ms ease-out'):'none';"
            + "e.style.transform=tr;e.style.opacity=op;}\n"
            + "function swap(url,fx,ms,clear){var n=old,o=cur;n.onload=function(){n.onload=null;"
            + "var from=fx==2?'translateX(100%)':fx==3?'translateY(100%)':fx==4?'scale(.86)':'none';"
            + "n.style.zIndex=3;o.style.zIndex=2;place(n,from,(fx==2||fx==3)?1:0,0);n.style.clipPath=fx==5?'inset(0 100% 0 0)':'none';"
            + "void n.offsetWidth;place(n,'none',clear?0:1,fx?ms:0);if(fx==5)n.style.clipPath='inset(0 0 0 0)';"
            + "if(fx==2)place(o,'translateX(-100%)',1,ms);else if(fx==3)place(o,'translateY(-100%)',1,ms);"
            // Без фону старий кадр під новим не лежить (обидва прозорі) — гасне так само, як перед відео.
            + "else if(clear||K)place(o,'none',0,fx?ms:0);"
            + "setTimeout(function(){if(cur===n){place(o,'none',0,0);}},(fx?ms:0)+60);cur=n;old=o;};n.src=url;}\n"
            + "function media(s){var m=s.media;if(!m){if(!v.paused)v.pause();v.style.display='none';return;}"
            + "v.style.display='block';if(v.dataset.src!==m.src){v.dataset.src=m.src;v.src=m.src;v.muted=!sound;if(!sound)snd.style.display='block';}"
            + "if(Math.abs(v.currentTime-m.pos)>1.5){try{v.currentTime=m.pos;}catch(e){}}"
            + "if(m.playing){var p=v.play();if(p&&p.catch)p.catch(function(){});}else v.pause();}\n"
            + "function tube(s){var t=s.yt;if(BR){ytWant=t||null;if(!t){y.style.display='none';ytPost();return;}y.style.display='block';"
            + "if(!yf){yf=document.createElement('iframe');yf.allow='autoplay; encrypted-media';"
            + "yf.style.cssText='border:0;width:100%;height:100%;pointer-events:none';"
            + "yf.src='http://'+location.hostname.replace(/\\./g,'-')+'.nip.io:'+(location.port||80)+'/ytweb';y.appendChild(yf);if(!sound)snd.style.display='block';}"
            + "ytPost();return;}"
            + "if(!t){if(ytId){ytId='';y.style.display='none';if(yt&&yt.stopVideo)yt.stopVideo();}return;}"
            + "y.style.display='block';ytWant=t;if(!window.YT){if(!document.getElementById('ytapi')){var g=document.createElement('script');"
            + "g.id='ytapi';g.src='https://www.youtube.com/iframe_api';document.head.appendChild(g);}return;}applyTube();}\n"
            + "function applyTube(){var t=ytWant;if(!t||!window.YT||!YT.Player)return;if(!yt){y.innerHTML='<div id=\"yp\"></div>';"
            + "yt=new YT.Player('yp',{videoId:t.id,width:'100%',height:'100%',playerVars:{autoplay:1,controls:0,rel:0,playsinline:1,"
            + "mute:sound?0:1,start:Math.floor(t.pos),origin:location.origin},events:{onReady:function(){ytId=t.id;applyTube();}}});"
            + "if(!sound)snd.style.display='block';return;}"
            + "if(!yt.getCurrentTime)return;if(ytId!==t.id){ytId=t.id;yt.loadVideoById(t.id,t.pos);return;}"
            + "if(Math.abs(yt.getCurrentTime()-t.pos)>2)yt.seekTo(t.pos,true);if(t.playing)yt.playVideo();else yt.pauseVideo();}\n"
            + "function onYouTubeIframeAPIReady(){applyTube();}\n"
            + "function apply(s){if(!F&&s.nobg!==undefined&&s.nobg!==K){location.reload();return;}"
            + "var first=seq==='';seq=s.seq;last=s;var isMedia=s.kind=='video'||s.kind=='youtube';"
            + "if(apply.frame!==s.frame){apply.frame=s.frame;swap((K?'/frame.png':'/frame.jpg')+'?plain=1&seq='+s.frame+'&w='+(innerWidth>1400?1920:1280),first?0:s.effect,s.ms,isMedia);}"
            + "media(s);tube(s);audio(s);caption(s);focus(s);}\n"
            + "function loop(){var x=new XMLHttpRequest();x.open('GET','/state?since='+seq);x.timeout=30000;"
            + "x.onload=function(){try{apply(JSON.parse(x.responseText));}catch(e){}loop();};"
            + "x.onerror=x.ontimeout=function(){setTimeout(loop,1500);};x.send();}\nloop();\n"
            + "</script></body></html>";
    }

    /// Пульт у браузері іншого пристрою: гортати, показати, сховати; на
    /// картинці зали палець веде указку, подвійний дотик наближає.
    static String remote() {
        return "<!doctype html><html><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,user-scalable=no\">"
            + "<title>" + W.t("Слово — пульт") + "</title><style>"
            + "body{margin:0;background:#0b0e13;color:#f3f5f8;font:17px sans-serif;text-align:center;-webkit-user-select:none;user-select:none}"
            + "#w{max-width:680px;margin:0 auto;padding:10px}"
            + "img{width:100%;aspect-ratio:16/9;background:#000;display:block;border-radius:14px;border:2px solid #ff5a5f;box-sizing:border-box;touch-action:none}"
            + ".r{display:flex;gap:8px;margin-top:8px}"
            + "button{flex:1;font:inherit;font-weight:600;padding:17px 4px;border:0;border-radius:14px;background:#1d2531;color:#fff}"
            + "button:active{background:#2a3648}.g{flex:2.2;background:linear-gradient(135deg,#6c8cff,#9b6cff)}"
            + "#t{padding:8px 4px 2px;color:#93a0b4;min-height:1.3em;font-size:14px}#h{color:#5f6b7d;font-size:13px;padding:10px 6px}"
            + "</style></head><body><div id=\"w\"><img id=\"i\"><div id=\"t\"></div>"
            + "<div class=\"r\"><button onclick=\"go('prev')\">&#9664;</button><button class=\"g\" onclick=\"go('show')\">"
            + W.t("Показати") + "</button><button onclick=\"go('next')\">&#9654;</button></div>"
            + "<div class=\"r\"><button onclick=\"go('notext')\">"
            + W.t("Без тексту") + "</button><button onclick=\"go('hide')\">" + W.t("Сховати") + "</button>"
            + "<button onclick=\"go('zoom&z=1')\">&#8634;</button></div>"
            + "<div class=\"r\"><button onclick=\"go('planprev')\">&#9198; " + W.t("План") + "</button><button onclick=\"go('playpause')\">&#9199;</button>"
            + "<button onclick=\"go('plannext')\">" + W.t("План") + " &#9197;</button>"
            + "<button onclick=\"go('clearcaption')\">&#10006; " + W.t("Титри") + "</button></div>"
            + "<div id=\"h\">" + W.t("На картинці: палець — указка, подвійний дотик — наблизити, ↺ — вихідний вигляд.") + "</div></div>"
            + "<script>\nvar pin=localStorage.getItem('slovo-pin')||'',n=0,img=document.getElementById('i'),zoomed=false,sent=0,tap=0;\n"
            + "function go(a){var x=new XMLHttpRequest();x.open('GET','/cmd?do='+a+'&pin='+encodeURIComponent(pin));"
            + "x.onload=function(){try{var r=JSON.parse(x.responseText);if(r.error=='pin'){pin=prompt('" + W.t("Код пульта") + "')||'';"
            + "localStorage.setItem('slovo-pin',pin);if(pin)go(a);return;}zoomed=r.zoom>1.001;"
            + "document.getElementById('t').textContent=r.title||'';}catch(e){}};x.send();}\n"
            + "function at(e){var r=img.getBoundingClientRect(),p=e.touches&&e.touches.length?e.touches[0]:e.changedTouches?e.changedTouches[0]:e;"
            + "return 'x='+((p.clientX-r.left)/r.width).toFixed(4)+'&y='+((p.clientY-r.top)/r.height).toFixed(4);}\n"
            + "function point(e,up){e.preventDefault();var now=Date.now();if(!up&&now-sent<70)return;sent=now;go('pointer&'+at(e)+(up?'&up=1':''));}\n"
            + "img.addEventListener('touchstart',function(e){var now=Date.now();if(now-tap<320){e.preventDefault();"
            + "go(zoomed?'zoom&z=1':'zoom&z=2.5&'+at(e));tap=0;return;}tap=now;point(e,false);});\n"
            + "img.addEventListener('touchmove',function(e){point(e,false);});img.addEventListener('touchend',function(e){point(e,true);});\n"
            + "img.addEventListener('mousemove',function(e){if(e.buttons)point(e,false);});img.addEventListener('mouseup',function(e){point(e,true);});\n"
            + "img.addEventListener('dblclick',function(e){go(zoomed?'zoom&z=1':'zoom&z=2.5&'+at(e));});\n"
            + "function pic(){img.src='/frame.jpg?w=640&bg=1&from=remote&n='+(n++);}\n"
            + "function loop(s){var x=new XMLHttpRequest();x.open('GET','/state?from=remote&since='+s);x.timeout=30000;"
            + "x.onload=function(){var q='';try{q=JSON.parse(x.responseText).seq;}catch(e){}pic();loop(q);};"
            + "x.onerror=x.ontimeout=function(){setTimeout(function(){loop('')},1500);};x.send();}\ngo('status');loop('');\n"
            + "</script></body></html>";
    }

    /// Програвач YouTube для сторінки зали, відкритої за числовою адресою: живе в рамці з адреси «…nip.io» (ім'я хоста,
    /// а не IP — з IP YouTube відмовляє багатьом роликам помилкою 150), стан і звук приймає повідомленнями від сторінки.
    static String youtubeFrame() {
        return "<!doctype html><html><head><meta charset=\"utf-8\"><title>YouTube</title>"
            + "<style>html,body{margin:0;background:#000;height:100%;overflow:hidden}#yp{position:absolute;left:0;top:0;width:100%;height:100%}</style></head>"
            + "<body><div id=\"yp\"></div><script>\nvar yt=null,ytId='',want=null,sound=false,ready=false;\n"
            + "function post(m){try{parent.postMessage(m,'*');}catch(e){}}\n"
            + "function apply(){var t=want;if(!window.YT||!YT.Player)return;"
            + "if(!t){if(yt&&ready&&ytId){ytId='';yt.stopVideo();}return;}"
            + "if(!yt){yt=new YT.Player('yp',{videoId:t.id,width:'100%',height:'100%',playerVars:{autoplay:1,controls:0,rel:0,playsinline:1,"
            + "mute:sound?0:1,start:Math.floor(t.pos),origin:location.origin},events:{onReady:function(){ytId=t.id;ready=true;apply();},"
            + "onError:function(e){post({slovoYtErr:e.data});}}});return;}"
            + "if(!ready||!yt.getCurrentTime)return;if(sound&&yt.isMuted&&yt.isMuted())yt.unMute();"
            + "if(ytId!==t.id){ytId=t.id;yt.loadVideoById(t.id,t.pos);return;}"
            + "if(Math.abs(yt.getCurrentTime()-t.pos)>2)yt.seekTo(t.pos,true);if(t.playing)yt.playVideo();else yt.pauseVideo();}\n"
            + "function onYouTubeIframeAPIReady(){apply();}\n"
            + "addEventListener('message',function(e){var d=e.data;if(e.source!==parent||!d||!d.slovoYt)return;want=d.t||null;sound=!!d.sound;apply();});\n"
            + "var g=document.createElement('script');g.src='https://www.youtube.com/iframe_api';document.head.appendChild(g);\n"
            + "post({slovoYtReady:1});\n"
            + "</script></body></html>";
    }

    /// Обгортка вбудованого програвача YouTube для шару зали в самій програмі.
    ///
    /// YouTube приймає таку сторінку лише зі справжньою адресою (`origin`: сторінка без адреси дає помилки 152/153).
    /// У шарі зали вона вантажиться з базовою адресою `https://<пакет програми>` (`loadDataWithBaseURL`) — з
    /// `http://127.0.0.1` багато роликів (великі лейбли) відмовляли помилкою 150. `/yt` на сервері лишився для
    /// перевірок і старих клієнтів.
    static String youtube(String id, boolean autoplay, int from) {
        return "<!doctype html><html><head><meta charset=\"utf-8\"><title>YouTube</title>"
            + "<style>html,body{margin:0;background:#000;height:100%;overflow:hidden}"
            + "#player{position:absolute;left:0;top:0;width:100%;height:100%}</style></head>"
            + "<body><div id=\"player\"></div><script>\nvar player,ticker;\n"
            + "function tick(){if(!player||!player.getCurrentTime)return;"
            + "try{slovo.time(player.getCurrentTime()||0,player.getDuration()||0);}catch(e){}}\n"
            + "function onYouTubeIframeAPIReady(){player=new YT.Player('player',{videoId:'" + id + "',width:'100%',height:'100%',"
            + "playerVars:{autoplay:" + (autoplay ? 1 : 0) + ",controls:0,rel:0,playsinline:1,iv_load_policy:3,fs:0,disablekb:1,"
            + "start:" + from + ",origin:location.origin},events:{"
            + "onReady:function(){if(!ticker)ticker=setInterval(tick,250);" + (autoplay ? "player.playVideo();" : "") + "},"
            + "onStateChange:function(e){try{slovo.state(e.data);}catch(x){}tick();},"
            + "onError:function(e){try{slovo.error(e.data);}catch(x){}}}});}\n"
            + "var tag=document.createElement('script');tag.src='https://www.youtube.com/iframe_api';"
            + "tag.onerror=function(){try{slovo.error(-1);}catch(x){}};document.head.appendChild(tag);\n"
            + "</script></body></html>";
    }
}
