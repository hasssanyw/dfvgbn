package com.wifianalyst.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.VpnService;
import android.os.Bundle;
import android.webkit.*;
import android.view.Display;
import android.view.WindowManager;
import android.location.LocationManager;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.*;

public class MainActivity extends Activity {
  static final int REQ_DNS_VPN=901;
  String pendingDnsIp="";
  WebView web;
  ExecutorService pool=Executors.newFixedThreadPool(12);
  HandlerCompat handler;
  @Override public void onCreate(Bundle b){super.onCreate(b);requestHighestRefreshRate();applyNativeTheme(false);
    web=new WebView(this);web.getSettings().setJavaScriptEnabled(true);web.getSettings().setDomStorageEnabled(true);
    web.setWebChromeClient(new WebChromeClient());web.setWebViewClient(new WebViewClient());
    web.addJavascriptInterface(new Bridge(),"AndroidBridge");setContentView(web);web.loadUrl("file:///android_asset/index.html");
    if(android.os.Build.VERSION.SDK_INT>=23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)
      requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},7);
  }
  private void applyNativeTheme(boolean light){
    final int lightFlags=android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
    int flags=getWindow().getDecorView().getSystemUiVisibility();
    if(light){
      getWindow().setStatusBarColor(0xffe2eaf4);
      getWindow().setNavigationBarColor(0xffe2eaf4);
      flags |= lightFlags;
    }else{
      getWindow().setStatusBarColor(0xff081426);
      getWindow().setNavigationBarColor(0xff081426);
      flags &= ~lightFlags;
    }
    getWindow().getDecorView().setSystemUiVisibility(flags);
  }

  // Ask Android to use the fastest refresh mode supported by this display.
  // The OS/device may still cap the actual rate according to battery and display policy.
  private void requestHighestRefreshRate(){
    if(android.os.Build.VERSION.SDK_INT<23)return;
    try{
      Display display=getWindowManager().getDefaultDisplay();
      Display.Mode[] modes=display.getSupportedModes();
      Display.Mode current=display.getMode();
      Display.Mode best=current;
      for(Display.Mode mode:modes){
        if(mode.getPhysicalWidth()==current.getPhysicalWidth() &&
           mode.getPhysicalHeight()==current.getPhysicalHeight() &&
           mode.getRefreshRate()>best.getRefreshRate())best=mode;
      }
      WindowManager.LayoutParams attrs=getWindow().getAttributes();
      attrs.preferredRefreshRate=best.getRefreshRate();
      if(best.getModeId()!=current.getModeId())attrs.preferredDisplayModeId=best.getModeId();
      getWindow().setAttributes(attrs);
    }catch(Exception ignored){}
  }

  @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
    super.onActivityResult(requestCode,resultCode,data);
    if(requestCode==REQ_DNS_VPN){
      if(resultCode==RESULT_OK && !pendingDnsIp.isEmpty()){
        Intent i=new Intent(this,DnsVpnService.class);i.setAction(DnsVpnService.ACTION_START);i.putExtra(DnsVpnService.EXTRA_DNS,pendingDnsIp);
        if(android.os.Build.VERSION.SDK_INT>=26)startForegroundService(i);else startService(i);
        js("window.dnsVpnStateCb(true,"+JSONObject.quote(pendingDnsIp)+",null)");
      }else js("window.dnsVpnStateCb(false,'',"+JSONObject.quote("VPN permission was not granted")+")");
      pendingDnsIp="";
    }
  }
  class Bridge {
    @JavascriptInterface public void setAppTheme(String theme){
      final boolean light="light".equalsIgnoreCase(theme);
      runOnUiThread(()->applyNativeTheme(light));
    }
    @JavascriptInterface public void requestDnsVpn(String ip){runOnUiThread(()->{
      if(ip==null || !ip.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")){js("window.dnsVpnStateCb(false,'','Invalid DNS IP')");return;}
      Intent prepare=VpnService.prepare(MainActivity.this);
      pendingDnsIp=ip;
      if(prepare!=null)startActivityForResult(prepare,REQ_DNS_VPN);
      else onActivityResult(REQ_DNS_VPN,RESULT_OK,null);
    });}
    @JavascriptInterface public void stopDnsVpn(){runOnUiThread(()->{Intent i=new Intent(MainActivity.this,DnsVpnService.class);i.setAction(DnsVpnService.ACTION_STOP);startService(i);js("window.dnsVpnStateCb(false,'',null)");});}
    @JavascriptInterface public void getDnsVpnState(){js("window.dnsVpnStateCb("+DnsVpnService.active+","+JSONObject.quote(DnsVpnService.activeDns)+",null)");}
    @JavascriptInterface public void testDns(String ip){pool.execute(()->{long ms=dns(ip);js("window.dnsCb("+JSONObject.quote(ip)+","+ms+")");});}
    @JavascriptInterface public void testDnsSingle(String ip){pool.execute(()->{long ms=dns(ip);js("window.dnsSingleCb("+JSONObject.quote(ip)+","+ms+")");});}
    @JavascriptInterface public void testMtu(String host){pool.execute(()->{
      JSONArray rows=new JSONArray();int best=0;double bestAvg=1e9;
      int[] sizes={576,1000,1200,1280,1300,1350,1400,1420,1440,1450,1460,1472,1480,1492,1500};
      for(int mtu:sizes){if(Thread.currentThread().isInterrupted())break;long[] vals=new long[3];int ok=0;
        for(int i=0;i<3;i++){long v=ping(host,mtu-28,true);vals[i]=v;if(v>=0)ok++;}
        long min=999999,max=0,sum=0;for(long v:vals)if(v>=0){min=Math.min(min,v);max=Math.max(max,v);sum+=v;}
        double avg=ok>0?(double)sum/ok:-1;int loss=(3-ok)*100/3;
        JSONObject o=new JSONObject();try{o.put("mtu",mtu);o.put("min",ok>0?min:"—");o.put("avg",ok>0?Math.round(avg):"—");o.put("max",ok>0?max:"—");o.put("loss",loss);rows.put(o);}catch(Exception e){}
        if(ok==3 && mtu>best){best=mtu;bestAvg=avg;}
      }
      js("window.mtuCb("+JSONObject.quote(host)+","+rows.toString()+","+best+")");
    });}
    @JavascriptInterface public void packetLoss(String host,int requestedCount){pool.execute(()->{int sent=(requestedCount==30||requestedCount==40||requestedCount==50)?requestedCount:20,received=0;long min=999999,max=0,sum=0;
      for(int i=0;i<sent;i++){long v=ping(host,32,false);if(v>=0){received++;min=Math.min(min,v);max=Math.max(max,v);sum+=v;}try{Thread.sleep(150);}catch(Exception e){}}
      int lost=sent-received;js("window.packetCb("+JSONObject.quote(host)+","+sent+","+received+","+lost+","+(received>0?min:0)+","+(received>0?sum/received:0)+","+(received>0?max:0)+")");
    });}
    @JavascriptInterface public void speedTest(){pool.execute(()->{
      double down=-1,up=-1;
      try{
        // Download phase: report rolling throughput while bytes are arriving.
        URL u=new URL("https://speed.cloudflare.com/__down?bytes=5000000");
        URLConnection c=u.openConnection();c.setConnectTimeout(10000);c.setReadTimeout(20000);
        long downloadStart=System.nanoTime(),total=0,lastBytes=0,lastTick=downloadStart;
        try(InputStream in=c.getInputStream()){
          byte[] b=new byte[16384];int count;
          while((count=in.read(b))!=-1){
            total+=count;long now=System.nanoTime();
            if(total-lastBytes>=131072 || now-lastTick>=120_000_000L){
              double seconds=(now-lastTick)/1e9;
              if(seconds>0){double live=((total-lastBytes)*8.0/seconds)/1e6;int progress=(int)Math.min(100,total*100L/5000000L);
                js("window.speedProgress('download',"+String.format(Locale.US,"%.2f",live)+","+progress+")");}
              lastBytes=total;lastTick=now;
            }
          }
        }
        long downloadElapsed=System.nanoTime()-downloadStart;
        if(downloadElapsed>0)down=(total*8.0/(downloadElapsed/1e9))/1e6;
        // Rolling samples above drive the live gauge; this average is the final result.
        if(down>0)js("window.speedProgress('download',"+String.format(Locale.US,"%.2f",down)+",100)");
        // Upload phase: flush measured chunks and publish rolling throughput.
        URL uu=new URL("https://speed.cloudflare.com/__up");
        HttpURLConnection h=(HttpURLConnection)uu.openConnection();h.setRequestMethod("POST");h.setDoOutput(true);
        h.setConnectTimeout(10000);h.setReadTimeout(20000);h.setFixedLengthStreamingMode(1000000);
        long uploadStart=System.nanoTime(),uploaded=0,lastUploaded=0,lastUploadTick=uploadStart;
        try(OutputStream o=h.getOutputStream()){
          byte[] b=new byte[8192];
          while(uploaded<1000000){
            int k=(int)Math.min(b.length,1000000-uploaded);o.write(b,0,k);uploaded+=k;
            if(uploaded-lastUploaded>=65536 || uploaded==1000000){
              o.flush();long now=System.nanoTime();double seconds=(now-lastUploadTick)/1e9;
              if(seconds>0){double live=((uploaded-lastUploaded)*8.0/seconds)/1e6;int progress=(int)(uploaded*100L/1000000L);
                js("window.speedProgress('upload',"+String.format(Locale.US,"%.2f",live)+","+progress+")");}
              lastUploaded=uploaded;lastUploadTick=now;
            }
          }
        }
        int response=h.getResponseCode();long uploadElapsed=System.nanoTime()-uploadStart;h.disconnect();
        if(response>=200 && response<400 && uploadElapsed>0)up=(1000000*8.0/(uploadElapsed/1e9))/1e6;
      }catch(Exception e){}
      js("window.speedCb("+(down>0?String.format(Locale.US,"%.2f",down):"null")+","+(up>0?String.format(Locale.US,"%.2f",up):"null")+","+JSONObject.quote(down>0?"Cloudflare speed test completed":"Speed test failed; check internet connection")+")");
    });}
    @JavascriptInterface public void scanDevices(){pool.execute(()->{JSONArray arr=new JSONArray();String ip=localIp();ExecutorService workers=Executors.newFixedThreadPool(32);List<Future<JSONObject>> tasks=new ArrayList<>();try{if(!ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")){js("window.devicesCb([])");workers.shutdownNow();return;}String prefix=ip.substring(0,ip.lastIndexOf('.')+1);for(int i=1;i<255;i++){final String target=prefix+i;tasks.add(workers.submit(()->{try{InetAddress a=InetAddress.getByName(target);if(a.isReachable(350)){JSONObject o=new JSONObject();o.put("ip",target);o.put("name","Device");return o;}}catch(Exception ignored){}return null;}));}long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(7);for(Future<JSONObject> f:tasks){long left=deadline-System.nanoTime();if(left<=0)break;try{JSONObject o=f.get(left,TimeUnit.NANOSECONDS);if(o!=null)arr.put(o);}catch(Exception ignored){}}}catch(Exception ignored){}finally{for(Future<?> f:tasks)if(!f.isDone())f.cancel(true);workers.shutdownNow();}js("window.devicesCb("+arr.toString()+")");});}
    @JavascriptInterface public void checkLocationServices(){
      boolean enabled=false;
      try{LocationManager lm=(LocationManager)getSystemService(Context.LOCATION_SERVICE);if(lm!=null){if(android.os.Build.VERSION.SDK_INT>=28)enabled=lm.isLocationEnabled();else enabled=lm.isProviderEnabled(LocationManager.GPS_PROVIDER)||lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);}}catch(Exception ignored){}
      js("window.locationServicesCb("+enabled+")");
    }
    @JavascriptInterface public void getCurrentDns(){pool.execute(()->{
      String found="";
      try{
        android.net.ConnectivityManager cm=(android.net.ConnectivityManager)getSystemService(Context.CONNECTIVITY_SERVICE);
        if(cm!=null){android.net.Network active=cm.getActiveNetwork();android.net.LinkProperties lp=active==null?null:cm.getLinkProperties(active);
          if(lp!=null)for(InetAddress address:lp.getDnsServers()){String candidate=address.getHostAddress();if(candidate!=null && candidate.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")){found=candidate;break;}}
        }
      }catch(Exception ignored){}
      js("window.currentDnsCb("+JSONObject.quote(found)+")");
    });}
    @JavascriptInterface public void wifiInfo(){pool.execute(()->{JSONObject o=new JSONObject();try{WifiManager wm=(WifiManager)getApplicationContext().getSystemService(Context.WIFI_SERVICE);WifiInfo wi=wm.getConnectionInfo();o.put("ssid",clean(wi.getSSID()));o.put("bssid",clean(wi.getBSSID()));o.put("rssi",wi.getRssi());o.put("frequency",wi.getFrequency());o.put("linkSpeed",wi.getLinkSpeed());}catch(Exception e){}js("window.wifiCb("+o.toString()+")");});}
    @JavascriptInterface public void scanWifiSpectrum(){pool.execute(()->{
      JSONObject out=new JSONObject();JSONArray networks=new JSONArray();
      android.content.BroadcastReceiver scanReceiver=null;
      boolean freshResults=false;
      try{
        WifiManager wm=(WifiManager)getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if(wm==null){out.put("scanStatus","wifi_service_unavailable");out.put("scanMessage","Android Wi-Fi service is unavailable");out.put("current",new JSONObject());out.put("networks",networks);out.put("scanCount",0);out.put("freshResults",false);js("window.spectrumCb("+out.toString()+")");return;}
        WifiInfo wi=wm.getConnectionInfo();JSONObject current=new JSONObject();
        current.put("ssid",clean(wi.getSSID()));current.put("bssid",clean(wi.getBSSID()));current.put("rssi",wi.getRssi());current.put("frequency",wi.getFrequency());current.put("linkSpeed",wi.getLinkSpeed());

        boolean locationEnabled=true;
        try{
          LocationManager lm=(LocationManager)getSystemService(Context.LOCATION_SERVICE);
          if(android.os.Build.VERSION.SDK_INT>=28) locationEnabled=lm!=null && lm.isLocationEnabled();
          else locationEnabled=lm!=null && (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)||lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER));
        }catch(Exception ignored){}
        if(!wm.isWifiEnabled()){
          out.put("scanStatus","wifi_disabled");
          out.put("scanMessage","Wi-Fi is disabled on this device");
        }else if(android.os.Build.VERSION.SDK_INT>=23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){
          out.put("scanStatus","permission_denied");
          out.put("scanMessage","ACCESS_FINE_LOCATION is not granted");
        }else if(android.os.Build.VERSION.SDK_INT>=23 && checkSelfPermission(Manifest.permission.CHANGE_WIFI_STATE)!=PackageManager.PERMISSION_GRANTED){
          out.put("scanStatus","change_wifi_permission_missing");
          out.put("scanMessage","CHANGE_WIFI_STATE is not declared or granted in AndroidManifest.xml");
        }else if(!locationEnabled){
          out.put("scanStatus","location_services_disabled");
          out.put("scanMessage","Android Location services are disabled");
        }else{
          final CountDownLatch scanFinished=new CountDownLatch(1);
          final java.util.concurrent.atomic.AtomicBoolean updated=new java.util.concurrent.atomic.AtomicBoolean(false);
          final android.content.IntentFilter filter=new android.content.IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
          scanReceiver=new android.content.BroadcastReceiver(){
            @Override public void onReceive(Context context,Intent intent){
              if(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(intent.getAction())){
                boolean changed=intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED,false);
                updated.set(changed);
                scanFinished.countDown();
              }
            }
          };
          try{
            if(android.os.Build.VERSION.SDK_INT>=33)getApplicationContext().registerReceiver(scanReceiver,filter,Context.RECEIVER_EXPORTED);
            else getApplicationContext().registerReceiver(scanReceiver,filter);
            boolean started=wm.startScan();
            if(started){
              boolean completed=scanFinished.await(12,TimeUnit.SECONDS);
              freshResults=completed && updated.get();
              out.put("scanStatus",freshResults?"fresh_results":"scan_not_updated");
              out.put("scanMessage",freshResults?"Fresh scan results broadcast received":"No fresh scan results broadcast received before timeout");
            }else{
              out.put("scanStatus","scan_rejected_or_throttled");
              out.put("scanMessage","WifiManager.startScan returned false; scan may be throttled or unavailable");
            }
          }catch(SecurityException e){
            out.put("scanStatus","permission_or_system_restriction");
            out.put("scanMessage",String.valueOf(e.getMessage()));
          }catch(InterruptedException e){
            Thread.currentThread().interrupt();
            out.put("scanStatus","scan_interrupted");
          }finally{
            if(scanReceiver!=null){try{getApplicationContext().unregisterReceiver(scanReceiver);}catch(Exception ignored){} scanReceiver=null;}
          }
        }

        // Read results after the scan broadcast (or use Android's cache if the scan was rejected/timed out).
        List<android.net.wifi.ScanResult> scans=wm.getScanResults();
        java.util.HashSet<String> seenBssids=new java.util.HashSet<>();
        if(scans!=null)for(android.net.wifi.ScanResult sr:scans){try{
          String bssid=sr.BSSID==null?"":sr.BSSID.toLowerCase(Locale.US);
          if(!bssid.isEmpty()&&!seenBssids.add(bssid))continue;
          JSONObject n=new JSONObject();n.put("ssid",clean(sr.SSID));n.put("bssid",clean(sr.BSSID));n.put("frequency",sr.frequency);n.put("level",sr.level);
          n.put("channelWidth",android.os.Build.VERSION.SDK_INT>=23?sr.channelWidth:0);
          n.put("capabilities",sr.capabilities==null?"":sr.capabilities);
          if(android.os.Build.VERSION.SDK_INT>=17){n.put("timestamp",sr.timestamp);long ageMs=Math.max(0,android.os.SystemClock.elapsedRealtime()-(sr.timestamp/1000L));n.put("ageMs",ageMs);}
          networks.put(n);
        }catch(Exception ignored){}}
        if(networks.length()==0 && !out.has("scanMessage"))out.put("scanMessage","Android returned zero Wi-Fi scan results");
        out.put("current",current);out.put("networks",networks);out.put("scanCount",networks.length());out.put("freshResults",freshResults);
        if(!out.has("scanStatus"))out.put("scanStatus","unknown");
      }catch(Exception e){
        if(scanReceiver!=null){try{getApplicationContext().unregisterReceiver(scanReceiver);}catch(Exception ignored){}}
        try{out.put("error",e.getClass().getSimpleName());out.put("scanStatus","scan_error");out.put("scanMessage",String.valueOf(e.getMessage()));out.put("current",new JSONObject());out.put("networks",networks);out.put("scanCount",networks.length());out.put("freshResults",false);}catch(Exception ignored){}
      }
      js("window.spectrumCb("+out.toString()+")");
    });}
    @JavascriptInterface public void shareText(String text){runOnUiThread(()->{Intent i=new Intent(Intent.ACTION_SEND);i.setType("text/plain");i.putExtra(Intent.EXTRA_TEXT,text);startActivity(Intent.createChooser(i,"WIFI Analyst"));});}
  }
  String clean(String s){return s==null?"Unavailable":s.replace("\"","");}
  String localIp(){try{WifiManager w=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);int v=w.getConnectionInfo().getIpAddress();return String.format(Locale.US,"%d.%d.%d.%d",v&255,(v>>8)&255,(v>>16)&255,(v>>24)&255);}catch(Exception e){return "Unavailable";}}
  String gateway(){try{WifiManager w=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);int v=w.getDhcpInfo().gateway;return String.format(Locale.US,"%d.%d.%d.%d",v&255,(v>>8)&255,(v>>16)&255,(v>>24)&255);}catch(Exception e){return "Unavailable";}}
  long dns(String ip){try{byte[] q=new byte[29];int id=(int)(System.nanoTime()&65535);q[0]=(byte)(id>>8);q[1]=(byte)id;q[2]=1;q[5]=1;int p=12;for(String s:"example.com".split("\\.")){byte[] a=s.getBytes("US-ASCII");q[p++]=(byte)a.length;for(byte b:a)q[p++]=b;}q[p++]=0;q[p++]=0;q[p++]=1;q[p++]=0;q[p]=1;
    byte[] buf=new byte[1500];long st=System.nanoTime();try(DatagramSocket ds=new DatagramSocket()){ds.setSoTimeout(2500);ds.send(new DatagramPacket(q,q.length,InetAddress.getByName(ip),53));DatagramPacket in=new DatagramPacket(buf,buf.length);ds.receive(in);if(in.getLength()<12||(buf[0]&255)!=(q[0]&255)||(buf[1]&255)!=(q[1]&255))return -1;int flags=((buf[2]&255)<<8)|(buf[3]&255);if((flags&0x8000)==0||(flags&15)!=0)return -1;return (System.nanoTime()-st)/1000000;}}catch(Exception e){return -1;}}
  long ping(String host,int payload,boolean df){try{ArrayList<String> c=new ArrayList<>(Arrays.asList("ping","-c","1","-W","2","-s",String.valueOf(payload)));if(df){c.add("-M");c.add("do");}c.add(host);Process p=new ProcessBuilder(c).redirectErrorStream(true).start();BufferedReader br=new BufferedReader(new InputStreamReader(p.getInputStream()));StringBuilder sb=new StringBuilder();String line;while((line=br.readLine())!=null)sb.append(line).append("\\n");String out=sb.toString();int code=p.waitFor();if(code!=0||!out.contains("bytes from"))return -1;java.util.regex.Matcher m=java.util.regex.Pattern.compile("time[=<]([0-9.]+)").matcher(out);if(m.find())return (long)Double.parseDouble(m.group(1));return 1;}catch(Exception e){return -1;}}
  void js(String s){runOnUiThread(()->{if(web!=null)web.evaluateJavascript(s,null);});}
  @Override public void onBackPressed(){if(web!=null){web.evaluateJavascript("(function(){var active=document.querySelector('.section.active');if(active&&active.id!=='home'){goHome();return 'handled';}return 'home';})()",value->{if(value==null||!value.contains("handled"))MainActivity.super.onBackPressed();});}else{super.onBackPressed();}}
  @Override public void onDestroy(){pool.shutdownNow();if(web!=null)web.destroy();super.onDestroy();}
  static class HandlerCompat {}
}
