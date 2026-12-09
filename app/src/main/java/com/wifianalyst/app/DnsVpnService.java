package com.wifianalyst.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicBoolean;

public class DnsVpnService extends VpnService {
  public static final String ACTION_START="com.wifianalyst.app.DNS_START";
  public static final String ACTION_STOP="com.wifianalyst.app.DNS_STOP";
  public static final String EXTRA_DNS="dns_ip";
  public static volatile boolean active=false;
  public static volatile String activeDns="";
  private ParcelFileDescriptor tun;
  private Thread worker;
  private final AtomicBoolean running=new AtomicBoolean(false);
  private static final String CHANNEL="dns_vpn_channel";

  @Override public int onStartCommand(Intent intent,int flags,int startId){
    if(intent!=null && ACTION_STOP.equals(intent.getAction())){stopTunnel();stopForeground(true);stopSelf();return START_NOT_STICKY;}
    String ip=intent==null?"":intent.getStringExtra(EXTRA_DNS);
    if(ip==null || !validIPv4(ip)){stopSelf();return START_NOT_STICKY;}
    stopTunnel();
    try{
      createNotificationChannel();
      startForeground(41,buildNotification(ip));
      Builder b=new Builder().setSession("WIFI Analyst DNS").setMtu(1500)
        .addAddress("10.77.0.1",32).addDnsServer(ip).addRoute(ip,32);
      tun=b.establish();
      if(tun==null)throw new IllegalStateException("VPN interface could not be established");
      active=true;activeDns=ip;running.set(true);
      worker=new Thread(()->forwardDns(ip),"WIFI-Analyst-DNS-Tunnel");worker.start();
    }catch(Exception e){active=false;activeDns="";stopTunnel();stopForeground(true);stopSelf();}
    return START_STICKY;
  }

  private void forwardDns(String dnsIp){
    byte[] packet=new byte[32767];
    try(FileInputStream in=new FileInputStream(tun.getFileDescriptor());FileOutputStream out=new FileOutputStream(tun.getFileDescriptor())){
      while(running.get()){
        int n=in.read(packet);if(n<28)continue;
        int version=(packet[0]>>4)&15,ihl=(packet[0]&15)*4;
        if(version!=4 || ihl<20 || n<ihl+8 || (packet[9]&255)!=17)continue;
        int total=u16(packet,2);if(total>n || total<ihl+8)continue;
        int srcPort=u16(packet,ihl),dstPort=u16(packet,ihl+2),udpLen=u16(packet,ihl+4);
        if(dstPort!=53 || udpLen<8 || ihl+udpLen>total)continue;
        int dnsLen=udpLen-8;byte[] dns=new byte[dnsLen];System.arraycopy(packet,ihl+8,dns,0,dnsLen);
        byte[] response;
        try(DatagramSocket socket=new DatagramSocket()){
          if(!protect(socket))continue;
          socket.setSoTimeout(4500);
          InetAddress server=InetAddress.getByName(dnsIp);
          socket.send(new DatagramPacket(dns,dns.length,server,53));
          byte[] buf=new byte[4096];DatagramPacket rp=new DatagramPacket(buf,buf.length);socket.receive(rp);
          response=new byte[rp.getLength()];System.arraycopy(buf,0,response,0,response.length);
        }catch(Exception timeout){continue;}
        byte[] reply=makeReply(packet,ihl,srcPort,response);
        out.write(reply);out.flush();
      }
    }catch(Exception ignored){}
  }

  private byte[] makeReply(byte[] req,int ihl,int clientPort,byte[] dns){
    int len=20+8+dns.length;byte[] p=new byte[len];p[0]=0x45;p[1]=0;
    put16(p,2,len);put16(p,4,(int)(System.nanoTime()&65535));put16(p,6,0x4000);p[8]=64;p[9]=17;
    // Reply source is the resolver; destination is the requesting app.
    System.arraycopy(req,16,p,12,4);System.arraycopy(req,12,p,16,4);
    put16(p,10,checksum(p,0,20));put16(p,20,53);put16(p,22,clientPort);put16(p,24,8+dns.length);put16(p,26,0);
    System.arraycopy(dns,0,p,28,dns.length);return p;
  }
  private int checksum(byte[] b,int off,int len){long sum=0;for(int i=off;i<off+len;i+=2){int v=(b[i]&255)<<8;if(i+1<off+len)v|=b[i+1]&255;sum+=v;}while((sum>>16)!=0)sum=(sum&65535)+(sum>>16);return (int)(~sum)&65535;}
  private int u16(byte[] b,int o){return ((b[o]&255)<<8)|(b[o+1]&255);}
  private void put16(byte[] b,int o,int v){b[o]=(byte)(v>>8);b[o+1]=(byte)v;}
  private boolean validIPv4(String ip){if(ip==null||!ip.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}"))return false;try{for(String x:ip.split("\\."))if(Integer.parseInt(x)>255)return false;return true;}catch(Exception e){return false;}}

  private void createNotificationChannel(){if(Build.VERSION.SDK_INT>=26){NotificationChannel c=new NotificationChannel(CHANNEL,"DNS connection",NotificationManager.IMPORTANCE_LOW);getSystemService(NotificationManager.class).createNotificationChannel(c);}}
  private Notification buildNotification(String ip){
    Intent open=new Intent(this,MainActivity.class);int flags=PendingIntent.FLAG_UPDATE_CURRENT;if(Build.VERSION.SDK_INT>=23)flags|=PendingIntent.FLAG_IMMUTABLE;
    PendingIntent pi=PendingIntent.getActivity(this,0,open,flags);
    Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,CHANNEL):new Notification.Builder(this);
    return b.setContentTitle("WIFI Analyst · DNS Changer").setContentText("Connected to "+ip).setSmallIcon(android.R.drawable.stat_sys_warning).setContentIntent(pi).setOngoing(true).build();
  }
  private void stopTunnel(){running.set(false);active=false;activeDns="";if(worker!=null){worker.interrupt();worker=null;}if(tun!=null){try{tun.close();}catch(Exception ignored){}tun=null;}}
  @Override public void onDestroy(){stopTunnel();super.onDestroy();}
}
