package local.lx04.panel;
import android.app.Activity;
import android.content.Intent;
import android.graphics.*;
import android.view.*;
import android.os.Bundle;
import java.net.*;
import java.io.*;
import java.util.concurrent.*;
import org.json.JSONObject;
public class Panel extends Activity {
  Board board;
  ScheduledExecutorService worker;
  volatile int port;
  public void onCreate(Bundle b){
    super.onCreate(b);port=getIntent().getIntExtra("port",0);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    board=new Board();setContentView(board);
  }
  public void onBackPressed(){board.lens.back();board.invalidate();}
  protected void onNewIntent(Intent i){super.onNewIntent(i);port=i.getIntExtra("port",port);}
  public void onWindowFocusChanged(boolean focus){super.onWindowFocusChanged(focus);if(focus)board.setSystemUiVisibility(5894);}
  protected void onResume(){
    super.onResume();
    worker=Executors.newSingleThreadScheduledExecutor();
    worker.scheduleWithFixedDelay(new Runnable(){public void run(){poll();}},0,1,TimeUnit.SECONDS);
  }
  protected void onPause(){worker.shutdownNow();super.onPause();}
  JSONObject request(int target,String path){
    if(target>0&&target<65536)try {
      HttpURLConnection c=(HttpURLConnection)new URL("http://127.0.0.1:"+target+path).openConnection(Proxy.NO_PROXY);
      c.setConnectTimeout(1200);c.setReadTimeout(1500);c.setInstanceFollowRedirects(false);
      try(BufferedReader r=new BufferedReader(new InputStreamReader(c.getInputStream(),"UTF-8"))){
        return new JSONObject(r.readLine());
      }finally{c.disconnect();}
    }catch(Exception ignored){}
    return null;
  }
  void poll(){
    final int target=port;
    final JSONObject data=request(target,"/data");
    final boolean visible=board.lens.open;
    final JSONObject devices=data!=null&&visible?
      request(target,board.lens.refresh.getAndSet(false)?"/portlens?refresh=1":"/portlens"):null;
    runOnUiThread(new Runnable(){public void run(){
      if(target!=port)return;
      board.update(data);
      if(visible&&board.lens.open)board.lens.update(devices);
    }});
  }
  class Board extends View {
    final PortLens lens=new PortLens(Panel.this);
    public boolean onTouchEvent(MotionEvent e){
      lens.touch(e,getWidth(),getHeight());
      postInvalidateOnAnimation();
      return true;
    }
    Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    int white=0xfff4f7fc,dim=0xffa2b4c9,green=0xff56e4c6,blue=0xff85b8ff;
    int[] loads={-1,-1},temps={-1,-1},watts={-1,-1};
    String[] clocks={"—","—"};
    long[][] hist=new long[4][60];int samples;
    long used,total;
    long[] rates={-1,-1};
    String[] names={"Ryzen 7 9800X3D","RTX 5080"};
    long stamp,received;boolean live;
    String clock="--:--:--";
    Board(){super(Panel.this);}
    void update(JSONObject d){
      long t=d==null?0:d.optLong("ts",0);
      if(t>0&&t!=stamp){
        stamp=t;received=android.os.SystemClock.elapsedRealtime();
        live=true;
        used=d.optLong("memUsed",-1);total=d.optLong("memTotal",-1);
        rates[0]=d.optLong("down",-1);rates[1]=d.optLong("up",-1);
        for(int j=0;j<2;j++){
          String k=j==0?"c":"g";
          loads[j]=d.optInt(k+"l",-1);temps[j]=d.optInt(k+"t",-1);
          double power=d.optDouble(k+"w",-1);
          watts[j]=power>=0&&power<Integer.MAX_VALUE?(int)Math.round(power):-1;
          int mhz=d.optInt(k+"f",-1);
          clocks[j]=mhz>0&&mhz<10000?String.format(java.util.Locale.US,"%.2f",mhz/1000.0):"—";
          names[j]=d.optString(k+"pu",names[j]).replace("AMD ","");
          hist[j][samples%60]=loads[j];
          hist[j+2][samples%60]=rates[j];
        }
        samples++;
      }
      if(android.os.SystemClock.elapsedRealtime()-received>7000)live=false;
      if(live)clock=new java.text.SimpleDateFormat("HH:mm:ss",java.util.Locale.US).format(new java.util.Date(stamp*1000+android.os.SystemClock.elapsedRealtime()-received));
      invalidate();
    }
    void text(Canvas c,String s,float x,float y,float size,int color,boolean bold,boolean right){
      p.setStyle(Paint.Style.FILL);p.setColor(color);p.setTextSize(size);
      p.setTypeface(Typeface.create("sans-serif",bold?Typeface.BOLD:Typeface.NORMAL));
      p.setTextAlign(right?Paint.Align.RIGHT:Paint.Align.LEFT);
      c.drawText(s,x,y,p);
    }
    void rect(Canvas c,float x,float y,float w,float h,float radius,int color){
      p.setStyle(Paint.Style.FILL);p.setColor(color);c.drawRoundRect(x,y,x+w,y+h,radius,radius,p);
    }
    float numberSize(String value,float size,float maxWidth){
      p.setTypeface(Typeface.create("sans-serif",Typeface.BOLD));
      p.setTextSize(size);
      return size*Math.min(1f,maxWidth/p.measureText(value));
    }
    void bar(Canvas c,int x,int y,int v,int color){
      rect(c,x,y,330,10,5,0xff2b3b50);
      if(v>0)rect(c,x,y,330*Math.min(v,100)/100f,10,5,color);
    }
    void graph(Canvas c,int row,int x,int bottom,int width,int height,int count,long peak,int color){
      if(!live)return;
      Path path=new Path();boolean prev=false;
      for(int a=0;a<count;a++){
        int idx=samples-count+a;long val=idx<0?-1:hist[row][idx%60];
        if(val<0){prev=false;continue;}
        float xx=x+a*width/(count-1f),yy=bottom-height*(float)val/peak;
        if(prev)path.lineTo(xx,yy);else path.moveTo(xx,yy);
        prev=true;
      }
      p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2.6f);c.drawPath(path,p);
    }
    String gb(long bytes){
      return String.format(java.util.Locale.US,"%.1f",bytes/1073741824.0);
    }
    void network(Canvas c,int j,long peak){
      int x=429+180*j,color=j==0?green:blue;
      int sign=j==0?1:-1;
      p.setColor(color);p.setStrokeWidth(3.5f);p.setStyle(Paint.Style.STROKE);
      c.drawLine(x+10,342-sign*11,x+10,342+sign*10,p);
      Path tip=new Path();tip.moveTo(x+1,342+sign);tip.lineTo(x+10,342+sign*10);tip.lineTo(x+19,342+sign);
      c.drawPath(tip,p);
      text(c,j==0?"下行":"上行",x+29,351,23,color,true,false);
      long b=live?rates[j]:-1;
      double speed=b;int scale=0;
      String[] units={"B/s","KB/s","MB/s","GB/s"};
      while(speed>=1024&&scale<3){speed/=1024;scale++;}
      String n=b<0?"—":String.format(java.util.Locale.US,scale==0||speed>=100?"%.0f":speed>=10?"%.1f":"%.2f",speed);
      text(c,n,x-1,404,n.length()>4?32:38,white,true,false);
      float w=p.measureText(n);
      if(b>=0)text(c,units[scale],x+5+w,403,18,dim,false,false);
      rect(c,x,441,150,1,0,0xff2b3b50);
      graph(c,2+j,x,441,150,24,30,peak,color);
    }
    protected void onDraw(Canvas c){
      c.drawColor(0xff090f19);c.save();c.scale(getWidth()/800f,getHeight()/480f);
      if(lens.open){
        if(lens.advance())postInvalidateOnAnimation();
        lens.draw(c);c.restore();return;
      }
      text(c,"硬件监控",23,42,28,white,true,false);
      int status=live?green:0xffffb564;
      rect(c,160,26,11,11,6,status);
      text(c,live?"USB 已连接":"等待电脑数据",180,39,19,status,false,false);
      if(!live||temps[0]>=0){
        text(c,"PortLens",389,39,19,dim,false,false);
        p.setColor(dim);p.setStrokeWidth(2.6f);
        c.drawLine(361,32,381,32,p);
        c.drawLine(369,24,361,32,p);c.drawLine(361,32,369,40,p);
      }
      if(live&&temps[0]<0)text(c,"CPU 温度未接入",593,39,18,dim,false,true);
      text(c,live?clock:"--:--:--",778,42,30,white,true,true);
      for(int j=0;j<2;j++){
        int x=20+j*388,color=j==0?green:blue;
        rect(c,x,62,372,235,20,0xff142031);
        text(c,j==0?"CPU":"GPU",x+21,102,29,color,true,false);
        text(c,names[j],x+351,100,20,dim,false,true);
        int t=live?temps[j]:-1,v=live?loads[j]:-1;
        String temp=t<0?"—":Integer.toString(t);
        text(c,temp,x+18,185,numberSize(temp,74,90),white,true,false);
        float w=p.measureText(temp);
        text(c,"°C",x+22+w,181,29,color,false,false);
        int power=live?watts[j]:-1;
        String value=power<0?"—":Integer.toString(power);
        text(c,"功耗",x+185,139,19,dim,false,false);
        float size=numberSize(value,37,65);
        p.setTextSize(size);
        float width=p.measureText(value);
        float left=x+204-(width+(power<0?0:25))/2;
        text(c,value,left,184,size,white,true,false);
        if(power>=0)text(c,"W",left+width+3,183,22,color,false,false);
        text(c,"占用率",x+350,139,19,dim,false,true);
        String load=v<0?"—":v+"%";
        text(c,load,x+351,184,numberSize(load,37,89),white,true,true);
        bar(c,x+21,202,v,color);
        text(c,j==0?"平均频率":"核心频率",x+21,242,18,dim,false,false);
        String freq=live?clocks[j]:"—";
        text(c,freq,x+20,278,numberSize(freq,30,72),white,true,false);
        float unitLeft=x+25+p.measureText(freq);
        if(!freq.equals("—"))text(c,"GHz",unitLeft,277,18,color,false,false);
        for(int a=0;a<3;a++)rect(c,x+146,229+a*24,205,1,0,0xff253449);
        graph(c,j,x+146,277,205,48,60,100,color);
      }
      int violet=0xffc3a6ff;
      rect(c,20,311,372,151,20,0xff142031);
      text(c,"内存",41,352,26,violet,true,false);
      text(c,"已用 / 总量",371,350,19,dim,false,true);
      boolean ok=live&&used>=0&&total>0&&used<=total;
      int percent=ok?(int)Math.round(used*100.0/total):-1;
      String m=ok?gb(used):"—";
      text(c,m,39,406,43,white,true,false);
      float end=39+p.measureText(m);
      text(c,ok?"/ "+gb(total)+" GB":"/ — GB",end+8,405,23,dim,false,false);
      text(c,ok?percent+"%":"—",371,405,36,white,true,true);
      bar(c,41,431,percent,violet);
      rect(c,408,311,372,151,20,0xff142031);
      rect(c,593,332,2,110,1,0xff2b3b50);
      long peak=1024;
      for(int a=Math.max(0,samples-30);a<samples;a++)
        peak=Math.max(peak,Math.max(hist[2][a%60],hist[3][a%60]));
      network(c,0,peak);network(c,1,peak);
      c.restore();
    }
  }
}

