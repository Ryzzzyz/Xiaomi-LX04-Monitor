package local.lx04.panel;

import android.graphics.*;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.widget.OverScroller;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** On-device PortLens view. Geometry, taps and swipes use the same 800 x 480 space. */
final class PortLens {
    volatile boolean open;
    final AtomicBoolean refresh = new AtomicBoolean();
    private boolean usb;
    private JSONObject state, detail;
    private final HashSet<String> folded = new HashSet<>();
    private final ArrayList<JSONObject> rows = new ArrayList<>();
    private final int[] offsets = new int[2];
    private final OverScroller scroller;
    private VelocityTracker velocity;
    private float startX,startY;
    private int startOffset;
    private boolean dragging,horizontal,stoppedFling;
    private int deviceCount, hubs, live;
    private boolean unavailable;
    private String updated = "";
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final int WHITE=0xfff4f7fc, DIM=0xffa2b4c9, MINT=0xff56e4c6,
        BLUE=0xff85b8ff, ORANGE=0xffffb564, CARD=0xff142031, TRACK=0xff2b3b50;
    private static final int TOP=111, HEIGHT=357;
    PortLens(android.content.Context context){scroller=new OverScroller(context);}
    private int tab(){return usb?1:0;}
    private int step(){return usb?60:73;}
    private int gap(){return usb?5:8;}
    private int limit(){return Math.max(0,rows.size()*step()-gap()-HEIGHT);}
    private int offset(){return offsets[tab()];}
    private void scroll(int y){offsets[tab()]=Math.max(0,Math.min(limit(),y));}
    boolean advance(){
        if(!scroller.computeScrollOffset())return false;
        scroll(scroller.getCurrY());
        return !scroller.isFinished();
    }
    private void stopTracking(){
        if(velocity!=null){velocity.recycle();velocity=null;}
    }
    void touch(MotionEvent e,int width,int height){
        float x=e.getX()*800f/width,y=e.getY()*480f/height;
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            stopTracking();
            stoppedFling=!scroller.isFinished();
            scroller.forceFinished(true);
            startX=x;startY=y;startOffset=offset();
            dragging=horizontal=false;
            velocity=VelocityTracker.obtain();
        }
        if(velocity==null)return;
        if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN){
            stopTracking();return;
        }
        velocity.addMovement(e);
        float dx=x-startX,dy=y-startY;
        if(open&&detail==null&&!dragging&&!horizontal&&Math.max(Math.abs(dx),Math.abs(dy))>12){
            horizontal=Math.abs(dx)>Math.abs(dy);
            dragging=!horizontal;
        }
        if(dragging)scroll(startOffset-Math.round(dy));
        if(action!=MotionEvent.ACTION_UP)return;
        if(dragging){
            velocity.computeCurrentVelocity(1000);
            int speed=Math.round(-velocity.getYVelocity()*480f/height);
            if(Math.abs(speed)>100&&limit()>0)
                scroller.fling(0,offset(),0,Math.max(-2600,Math.min(speed,2600)),0,0,0,limit());
        }else if(horizontal){
            if(Math.abs(dx)>70&&Math.abs(dx)>Math.abs(dy))select(dx<0);
        }else if(!stoppedFling)gesture(startX,startY,x,y);
        stopTracking();
    }

    void back(){
        scroller.forceFinished(true);
        stopTracking();
        if(detail!=null){detail=null;return;}
        open=false;
    }
    private void select(boolean isUsb){
        usb=isUsb;
        detail=null;
        rebuild();
    }
    private static String key(JSONObject row){
        return row.optString("path")+"|"+row.optString("id")+"|"+row.optString("name")+"|"+row.optString("source");
    }
    void update(JSONObject data){
        unavailable=data==null;
        state=data;
        long timestamp=state==null?0:state.optLong("ts");
        updated=timestamp>0?new java.text.SimpleDateFormat("HH:mm:ss",Locale.US)
            .format(new java.util.Date(timestamp*1000)):"";
        rebuild();
    }
    private void rebuild(){
        rows.clear();
        deviceCount=hubs=live=0;
        String selected=detail==null?null:key(detail);
        detail=null;
        JSONArray list=state==null?null:state.optJSONArray(usb?"devices":"items");
        int skip=-1;
        for(int i=0;list!=null&&i<list.length();i++){
            JSONObject o=list.optJSONObject(i);
            if(o==null)continue;
            if(usb){
                boolean hub=o.optBoolean("hub");
                if(hub)hubs++;else deviceCount++;
                int depth=o.optInt("depth",0);
                if(skip>=0&&depth>skip)continue;
                skip=hub&&folded.contains(o.optString("path"))?depth:-1;
            }else if(o.optBoolean("online")&&o.optInt("level",-1)>=0)live++;
            rows.add(o);
            if(selected!=null&&selected.equals(key(o)))detail=o;
        }
        scroll(offset());
    }
    void gesture(float sx,float sy,float x,float y){
        float dx=x-sx,dy=y-sy;
        boolean tap=Math.abs(dx)<20&&Math.abs(dy)<20;
        if(!open){
            boolean swipeLeft=dx< -70 && -dx>Math.abs(dy)*1.2f;
            if(swipeLeft||(tap&&y<=60&&x>=342&&x<=482)){
                state=null;unavailable=false;updated="";offsets[0]=offsets[1]=0;
                select(false);open=true;
            }
            return;
        }
        if(detail!=null){if(tap)detail=null;return;}
        if(!tap)return;
        if(y<70){
            if(x>=220&&x<518)select(x>=369);
            else if(x>=541&&x<657)refresh.set(true);
            else if(x>=657)back();
        }else if(y>=TOP&&y<TOP+HEIGHT){
            int at=(int)(y-TOP)+offset();
            int index=at/step();
            if(index>=rows.size()||at%step()>=step()-gap())return;
            JSONObject row=rows.get(index);
            if(usb&&x>=700&&row.optBoolean("hub")&&row.optInt("children")>0){
                String path=row.optString("path");
                if(!folded.remove(path))folded.add(path);
                rebuild();
            }else detail=row;
        }
    }
    private void box(Canvas c,float x,float y,float w,float h,float r,int color){
        p.setStyle(Paint.Style.FILL);p.setColor(color);c.drawRoundRect(x,y,x+w,y+h,r,r,p);
    }
    private void pen(int col,float width){
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(width);p.setColor(col);
        p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
    }
    private void text(Canvas c,String s,float x,float y,int size,int col,boolean bold,Paint.Align align,float max){
        p.setStyle(Paint.Style.FILL);p.setColor(col);p.setTextSize(size);
        p.setTypeface(bold?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);p.setTextAlign(align);
        if(max>0&&p.measureText(s)>max){
            int n=p.breakText(s,true,max-p.measureText("…"),null);
            if(n>0&&Character.isHighSurrogate(s.charAt(n-1)))n--;
            s=s.substring(0,n)+"…";
        }
        c.drawText(s,x,y,p);
    }
    private void label(Canvas c,String s,float x,float y,int size,int col,boolean bold,float max){
        text(c,s,x,y,size,col,bold,Paint.Align.LEFT,max);
    }
    private void center(Canvas c,String s,float x,float y,int size,int col,boolean bold){
        text(c,s,x,y,size,col,bold,Paint.Align.CENTER,0);
    }
    private void right(Canvas c,String s,float x,float y,int size,int col,boolean bold,float max){
        text(c,s,x,y,size,col,bold,Paint.Align.RIGHT,max);
    }
    private void chevron(Canvas c,float x,float y,int turn,int col){
        c.save();c.rotate(turn,x,y);pen(col,3);
        c.drawLine(x-4,y-7,x+3,y,p);c.drawLine(x+3,y,x-4,y+7,p);c.restore();
    }
    private static String status(JSONObject o){
        String detail=o.optString("detail");
        if(!detail.isEmpty())return detail;
        return o.optBoolean("online")?"已连接":o.optInt("level",-1)>=0?"上次记录":"未确认连接";
    }
    private static String children(JSONObject o){
        int n=o.optInt("children",-1);
        return n<0?"下挂未知":"下挂 "+n+" 台";
    }
    private void symbol(Canvas c,String name,float x,float y,int col){
        c.save();c.translate(x,y);pen(col,2.5f);
        String n=name.toLowerCase(Locale.US);
        if(n.contains("azoth")||n.contains("键盘")||n.contains("keyboard")){
            c.drawRoundRect(-16,-10,16,10,3,3,p);
            for(int a=-10;a<=10;a+=5){c.drawPoint(a,-4,p);c.drawPoint(a,0,p);}
            c.drawLine(-6,5,6,5,p);
        }else if(n.contains("scorpio")||n.contains("耳机")||n.contains("head")||n.contains("天蝎")){
            c.drawArc(-13,-14,13,12,180,180,false,p);
            c.drawRoundRect(-13,-1,-6,12,3,3,p);c.drawRoundRect(6,-1,13,12,3,3,p);
        }else if(n.contains("g502")||n.contains("mouse")||n.contains("鼠标")||n.contains("lightspeed")){
            c.drawRoundRect(-10,-15,10,15,10,10,p);c.drawLine(0,-9,0,-4,p);
        }else{
            c.drawRoundRect(-14,-8,11,8,3,3,p);c.drawLine(15,-3,15,3,p);box(c,-10,-4,14,8,1,col);
        }
        c.restore();
    }
    private void battery(Canvas c,JSONObject o,float y,float h){
        boolean online=o.optBoolean("online");
        int level=o.optInt("level",-1);
        boolean valid=level>=0&&level<=100;
        int col=!online||!valid?DIM:level<=20?ORANGE:MINT;
        String name=o.optString("name");
        box(c,20,y,760,h,16,CARD);
        float mid=y+h/2;
        box(c,37,mid-24,48,48,14,online?0xff1c3b42:0xff233146);
        symbol(c,name,61,mid,col);
        label(c,name,104,mid-2,24,WHITE,true,334);
        label(c,o.optString("source")+"  ·  "+status(o),104,mid+22,17,DIM,false,340);
        box(c,464,mid-6,155,12,6,TRACK);
        if(valid&&level>0)box(c,464,mid-6,155*level/100f,12,6,col);
        right(c,valid?level+"%":"未上报",726,mid+(valid?11:7),valid?30:21,col,true,100);
        chevron(c,754,mid,0,DIM);
    }
    private void device(Canvas c,JSONObject o,float y,float h){
        boolean hub=o.optBoolean("hub");
        int col=hub?BLUE:MINT;
        String path=o.optString("path");
        float mid=y+h/2;
        box(c,20,y,760,h,12,CARD);
        float x=39+Math.min(o.optInt("depth"),6)*11;
        if(x>39){pen(0xff43526a,2);c.drawLine(x-10,mid-7,x-10,mid,p);c.drawLine(x-10,mid,x-5,mid,p);}
        if(hub){
            pen(col,2.4f);c.drawRoundRect(x,mid-9,x+26,mid+9,4,4,p);
            for(int k=0;k<3;k++)c.drawLine(x+6+7*k,mid-2,x+6+7*k,mid+2,p);
        }else{
            pen(col,2.2f);c.drawRoundRect(x+5,mid-12,x+20,mid-1,2,2,p);
            c.drawRoundRect(x+2,mid-2,x+23,mid+8,3,3,p);c.drawLine(x+12,mid+8,x+12,mid+13,p);
        }
        label(c,o.optString("name"),x+40,mid-1,20,WHITE,true,510-x);
        label(c,path+(hub?"   ·   "+children(o):""),x+40,mid+20,16,DIM,false,487-x);
        right(c,o.optString("speed"),704,mid+8,22,col,true,147);
        boolean expand=hub&&o.optInt("children")>0;
        chevron(c,749,mid,expand&&!folded.contains(path)?90:0,expand?BLUE:DIM);
    }
    private void details(Canvas c){
        JSONObject o=detail;
        c.drawColor(0xb3070c15);box(c,64,64,672,352,22,CARD);
        int col=usb?BLUE:MINT;
        label(c,usb?(o.optBoolean("hub")?"USB 集线器":"USB 设备"):"无线设备",96,109,21,col,true,500);
        pen(DIM,3);c.drawLine(684,91,700,107,p);c.drawLine(684,107,700,91,p);
        String name=o.optString("name");
        p.setTextSize(26);p.setTypeface(Typeface.DEFAULT_BOLD);
        int split=p.breakText(name,true,602,null);
        if(split>0&&Character.isHighSurrogate(name.charAt(split-1)))split--;
        label(c,name.substring(0,split),96,152,26,WHITE,true,604);
        if(split<name.length())label(c,name.substring(split),96,183,25,WHITE,true,604);
        box(c,96,199,608,1,0,TRACK);
        String[] keys=usb?new String[]{"端口路径","连接速率","设备标识"}:new String[]{"连接方式","设备状态","剩余电量"};
        int level=o.optInt("level",-1);
        String[] values=usb?new String[]{o.optString("path"),o.optString("speed"),o.optString("id")}:
            new String[]{o.optString("source"),status(o),level<0?"未上报":level+"%"};
        for(int i=0;i<3;i++){
            label(c,keys[i],96,237+i*44,21,DIM,false,160);
            right(c,values[i],704,237+i*44,23,WHITE,true,448);
        }
        center(c,usb?(o.optBoolean("hub")?children(o)+"，仅统计直连设备":"链路速率为协商档位，≥ 表示下限"):
            !o.optBoolean("online")&&level>=0?"上次记录，非当前电量":level<0?"请唤醒设备后刷新":"电量由设备或系统上报",400,387,18,DIM,false);
    }
    void draw(Canvas c){
        box(c,20,15,45,45,13,0xff193b40);
        pen(MINT,2.5f);
        c.drawLine(32,29,53,29,p);c.drawLine(42.5f,29,42.5f,46,p);
        c.drawLine(32,46,53,46,p);
        for(int k=0;k<2;k++){box(c,29,26+17*k,7,7,2,MINT);box(c,49,26+17*k,7,7,2,MINT);}
        label(c,"PortLens",76,47,28,WHITE,true,142);
        box(c,220,12,298,50,15,CARD);box(c,224+(usb?145:0),16,145,42,12,usb?0xff244268:0xff1a4145);
        center(c,"无线电量",296,45,21,usb?DIM:MINT,true);
        center(c,"USB 端口",441,45,21,usb?BLUE:DIM,true);
        pen(MINT,2.6f);c.drawArc(553,27,573,47,-50,300,false,p);
        c.drawLine(570,22,570,30,p);c.drawLine(562,30,570,30,p);
        label(c,"刷新",583,44,20,MINT,true,67);
        box(c,661,12,119,50,14,CARD);chevron(c,688,37,180,WHITE);
        label(c,"返回",707,45,21,WHITE,true,67);
        boolean loaded=!updated.isEmpty();
        boolean busy=refresh.get()||(state!=null&&state.optBoolean("busy"));
        String error=unavailable?"等待电脑连接":state==null?"":state.optString("error");
        boolean partial=state!=null&&state.optBoolean(usb?"usbPartial":"batteryPartial");
        String summary=usb?"设备 "+deviceCount+"    集线器 "+hubs:"已获取电量 "+live+" / "+rows.size();
        if(loaded)label(c,summary,24,96,19,DIM,false,382);
        if(loaded)right(c,busy?"正在刷新…":partial?"部分设备读取失败":updated+" 更新",775,96,18,partial?ORANGE:DIM,false,350);
        if(rows.isEmpty()){
            String message=!error.isEmpty()?error:!loaded?"正在读取设备…":usb?"未发现 USB 设备":"未发现无线设备";
            center(c,message,400,249,26,WHITE,true);
            center(c,!loaded&&error.isEmpty()?"请稍候":"连接或唤醒设备后，点右上角刷新",400,292,19,DIM,false);
        }
        int step=step(),offset=offset();
        c.save();
        c.clipRect(0,TOP,800,TOP+HEIGHT);
        for(int pos=offset/step;pos<rows.size()&&pos*step-offset<HEIGHT;pos++){
            int y=TOP+pos*step-offset;
            if(usb)device(c,rows.get(pos),y,step-gap());
            else battery(c,rows.get(pos),y,step-gap());
        }
        if(limit()>0){
            float thumb=Math.max(32,HEIGHT*(float)HEIGHT/(HEIGHT+limit()));
            box(c,788,TOP,4,HEIGHT,2,CARD);
            box(c,788,TOP+(HEIGHT-thumb)*offset/limit(),4,thumb,2,usb?BLUE:MINT);
        }
        c.restore();
        if(detail!=null)details(c);
    }
}
