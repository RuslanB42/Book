package app.polka.nativeapp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A reader of DjVu documents (the public DjVu v3 format): one file with several pages (bundled) or a single page.
 * Decodes the three picture layers of a page (the JB2 black-and-white mask, the IW44 background and foreground, the
 * palette of text colours), composes them and gives the page as ARGB pixels at the size asked for.
 * Nothing here depends on Android, so the decoder can be run and tested on a plain JVM.
 */
final class Djvu {
    /** A file this reader cannot open (not DjVu, damaged, or a kind of DjVu it does not handle). */
    static final class Unsupported extends RuntimeException {
        Unsupported(String m){super(m);}
    }

    private final byte[] d;
    private final List<Page> pages=new ArrayList<>();
    private final Map<Integer,Jb2.Dict> dicts=new HashMap<>();
    private final List<String> ids=new ArrayList<>();
    private final List<Integer> offsets=new ArrayList<>();

    // ───────────────────────── container ─────────────────────────

    private static int u32(byte[] b,int o){return ((b[o]&255)<<24)|((b[o+1]&255)<<16)|((b[o+2]&255)<<8)|(b[o+3]&255);}
    private static int u16(byte[] b,int o){return ((b[o]&255)<<8)|(b[o+1]&255);}
    private static int u24(byte[] b,int o){return ((b[o]&255)<<16)|((b[o+1]&255)<<8)|(b[o+2]&255);}
    private static String id4(byte[] b,int o){return new String(b,o,4,java.nio.charset.StandardCharsets.ISO_8859_1);}

    /** A chunk of the IFF container: [off,end) is its data, for a FORM the data starts with the 4 letters of its kind. */
    private static final class Chunk {
        final String id;final int off,end;
        Chunk(String id,int off,int end){this.id=id;this.off=off;this.end=end;}
        String kind(byte[] d){return id.equals("FORM")?id4(d,off):"";}
        int dataOff(){return id.equals("FORM")?off+4:off;}
    }

    private static List<Chunk> chunks(byte[] d,int from,int to){
        List<Chunk> out=new ArrayList<>();int o=from;
        while(o+8<=to){String id=id4(d,o);int len=u32(d,o+4);if(len<0||o+8+len>to)len=Math.max(0,to-o-8);
            out.add(new Chunk(id,o+8,o+8+len));o+=8+len+(len&1);}
        return out;}

    Djvu(byte[] data){
        d=data;
        if(d.length<16||!id4(d,0).equals("AT&T")||!id4(d,4).equals("FORM"))throw new Unsupported("Это не файл DjVu");
        Chunk root=new Chunk("FORM",12,Math.min(d.length,12+u32(d,8)));
        String kind=id4(d,12);
        if(kind.equals("DJVU")){pages.add(new Page(this,new Chunk("FORM",12,root.end)));return;}
        if(!kind.equals("DJVM"))throw new Unsupported("Этот вид DjVu не поддерживается");
        List<Chunk> kids=chunks(d,16,root.end);
        Chunk dirm=null;for(Chunk c:kids)if(c.id.equals("DIRM")){dirm=c;break;}
        if(dirm==null)throw new Unsupported("В документе DjVu нет оглавления");
        readDirectory(dirm,kids);
    }

    private void readDirectory(Chunk dirm,List<Chunk> kids){
        int o=dirm.off;int flags=d[o]&255;boolean bundled=(flags&0x80)!=0;int n=u16(d,o+1);o+=3;
        if(!bundled)throw new Unsupported("DjVu из нескольких файлов не поддерживается");
        int[] offs=new int[n];for(int i=0;i<n;i++){offs[i]=u32(d,o);o+=4;}
        byte[] z=Bzz.decode(d,o,dirm.end);
        int[] fl=new int[n];int p=3*n;for(int i=0;i<n;i++)fl[i]=z[p+i]&255;p+=n;
        for(int i=0;i<n;i++){
            int s=p;while(p<z.length&&z[p]!=0)p++;String id=new String(z,s,p-s,java.nio.charset.StandardCharsets.UTF_8);p++;
            String name=id;if((fl[i]&0x80)!=0){s=p;while(p<z.length&&z[p]!=0)p++;name=new String(z,s,p-s,java.nio.charset.StandardCharsets.UTF_8);p++;}
            if((fl[i]&0x40)!=0){while(p<z.length&&z[p]!=0)p++;p++;}
            ids.add(id);ids.add(name);offsets.add(offs[i]);
            if((fl[i]&63)==1&&id4(d,offs[i]).equals("FORM")){int len=u32(d,offs[i]+4);pages.add(new Page(this,new Chunk("FORM",offs[i]+8,Math.min(d.length,offs[i]+8+len))));}
        }
    }

    /** The shared dictionary a page asks for by the name of an included file, or null. */
    private synchronized Jb2.Dict shared(String ref){
        for(int i=0;i<offsets.size();i++){
            if(!ids.get(2*i).equals(ref)&&!ids.get(2*i+1).equals(ref))continue;
            Jb2.Dict got=dicts.get(i);if(got!=null)return got;
            int o=offsets.get(i);if(!id4(d,o).equals("FORM"))return null;
            int end=Math.min(d.length,o+8+u32(d,o+4));
            for(Chunk c:chunks(d,o+12,end))if(c.id.equals("Djbz")){
                Jb2.Dict dict=Jb2.decodeDict(d,c.off,c.end,null);dicts.put(i,dict);return dict;}
            return null;}
        return null;}

    int pageCount(){return pages.size();}
    /** Width and height of a page as shown (after its rotation). */
    int[] pageSize(int i){return pages.get(i).size();}
    /** The page as ARGB, as wide as possible but not wider than [maxWidth]; out[0]=width, out[1]=height. */
    int[] render(int i,int maxWidth,int[] out){return pages.get(i).render(maxWidth,out);}

    // ───────────────────────── page ─────────────────────────

    private static final class Page {
        final Djvu doc;final Chunk form;
        int w,h,rotation;boolean ready;
        Page(Djvu doc,Chunk form){this.doc=doc;this.form=form;info();}
        private void info(){
            byte[] d=doc.d;
            for(Chunk c:chunks(d,form.off+4,form.end))if(c.id.equals("INFO")){
                if(c.end-c.off<5)throw new Unsupported("Повреждённая страница DjVu");
                w=u16(d,c.off);h=u16(d,c.off+2);
                int flags=c.end-c.off>9?d[c.off+9]&255:0;
                rotation=flags==5?90:flags==2?180:flags==6?270:0;
                if(w<=0||h<=0)throw new Unsupported("Страница DjVu без размеров");
                return;}
            throw new Unsupported("У страницы DjVu нет заголовка");
        }
        int[] size(){return rotation==90||rotation==270?new int[]{h,w}:new int[]{w,h};}

        int[] render(int maxWidth,int[] out){
            byte[] d=doc.d;
            Jb2.Dict dict=null;Jb2.Image mask=null;Iw fg=null,bg=null;Palette pal=null;
            Chunk sjbz=null,fgbz=null;List<Chunk> bgs=new ArrayList<>();Chunk fg44=null;String incl=null;
            for(Chunk c:chunks(d,form.off+4,form.end)){
                switch(c.id){
                    case "Sjbz":sjbz=c;break;
                    case "Djbz":dict=Jb2.decodeDict(d,c.off,c.end,null);break;
                    case "INCL":incl=new String(d,c.off,c.end-c.off,java.nio.charset.StandardCharsets.UTF_8).trim();break;
                    case "FG44":fg44=c;break;
                    case "BG44":case "BM44":case "PM44":bgs.add(c);break;
                    case "FGbz":fgbz=c;break;
                    default:break;}}
            if(incl!=null&&dict==null)dict=doc.shared(incl);
            if(sjbz!=null)mask=Jb2.decodeImage(d,sjbz.off,sjbz.end,dict,w,h);
            if(fg44!=null){fg=new Iw();fg.add(d,fg44.off,fg44.end);}
            if(!bgs.isEmpty()){bg=new Iw();for(Chunk c:bgs)bg.add(d,c.off,c.end);}
            if(fgbz!=null&&mask!=null)pal=Palette.read(d,fgbz.off,fgbz.end,mask.blits.size());
            int[] px=compose(mask,bg,fg,pal,maxWidth,out);
            return rotate(px,out);
        }

        private int[] rotate(int[] px,int[] wh){
            int ow=wh[0],oh=wh[1];
            if(rotation==0)return px;
            if(rotation==180){for(int i=0,j=px.length-1;i<j;i++,j--){int t=px[i];px[i]=px[j];px[j]=t;}return px;}
            int[] r=new int[px.length];
            for(int y=0;y<oh;y++)for(int x=0;x<ow;x++){
                if(rotation==90)r[x*oh+(oh-1-y)]=px[y*ow+x];else r[(ow-1-x)*oh+y]=px[y*ow+x];}
            wh[0]=oh;wh[1]=ow;return r;}

        /** Composes the layers: where the mask is set the foreground shows, elsewhere the background. */
        private int[] compose(Jb2.Image mask,Iw bg,Iw fg,Palette pal,int maxWidth,int[] wh){
            int f=Math.max(1,w/Math.max(1,maxWidth));
            int ow=(w+f-1)/f,oh=(h+f-1)/f;wh[0]=ow;wh[1]=oh;
            int[] bgPix=bg!=null?bg.pixels():null;int bgw=bg!=null?bg.w:1,bgScale=bg!=null?Math.max(1,Math.round(w/(float)bg.w)):1;
            int[] fgPix=fg!=null?fg.pixels():null;int fgw=fg!=null?fg.w:1,fgScale=fg!=null?Math.max(1,Math.round(w/(float)fg.w)):1;
            char[] m=mask!=null?mask.paint(pal!=null):null;
            int[] out=new int[ow*oh];
            if(m==null&&bgPix==null&&fgPix!=null){bgPix=fgPix;bgw=fgw;bgScale=fgScale;fgPix=null;}
            int area=f*f;
            for(int oy=0;oy<oh;oy++){
                for(int ox=0;ox<ow;ox++){
                    int r=0,g=0,b=0,n=0;
                    for(int sy=0;sy<f;sy++){
                        int yt=oy*f+sy;if(yt>=h)break;int yb=h-1-yt;
                        for(int sx=0;sx<f;sx++){
                            int x=ox*f+sx;if(x>=w)break;
                            int c;int mv=m!=null?m[yb*w+x]:0;
                            if(mv!=0){
                                if(pal!=null)c=pal.color(mv-1);
                                else if(fgPix!=null)c=fgPix[Math.min(yb/fgScale,fgPix.length/fgw-1)*fgw+Math.min(x/fgScale,fgw-1)];
                                else c=0;
                            }else if(bgPix!=null)c=bgPix[Math.min(yb/bgScale,bgPix.length/bgw-1)*bgw+Math.min(x/bgScale,bgw-1)];
                            else c=0xffffff;
                            r+=(c>>16)&255;g+=(c>>8)&255;b+=c&255;n++;}}
                    if(n==0)n=1;
                    out[oy*ow+ox]=0xff000000|((r/n)<<16)|((g/n)<<8)|(b/n);}}
            return out;}
    }

    // ───────────────────────── palette ─────────────────────────

    /** The colours of the text, one for each piece of the mask (chunk FGbz). */
    private static final class Palette {
        int[] colors;int[] index;
        static Palette read(byte[] d,int off,int end,int blits){
            int version=d[off]&255;if((version&0x7f)!=0)return null;
            int n=u16(d,off+1);int o=off+3;
            Palette p=new Palette();p.colors=new int[n];
            for(int i=0;i<n;i++){p.colors[i]=((d[o+2]&255)<<16)|((d[o+1]&255)<<8)|(d[o]&255);o+=3;}   // stored as BGR
            if((version&0x80)==0)return null;
            int count=u24(d,o);o+=3;
            if(count!=blits)return null;
            byte[] z=Bzz.decode(d,o,end);
            p.index=new int[count];
            for(int i=0;i<count;i++){int v=u16(z,2*i);if(v>=n)return null;p.index[i]=v;}
            return p;}
        int color(int blit){return colors[index[blit]];}
    }

    // ───────────────────────── ZP arithmetic coder ─────────────────────────

    static final class Zp {
        private static final int[] FFZ=new int[256];
        static{for(int i=0;i<256;i++){int c=0;for(int j=i;(j&0x80)!=0;j<<=1)c++;FFZ[i]=c;}}
        private final byte[] d;private int pos;private final int end;
        private int a,c,f,scount,buffer;

        Zp(byte[] d,int off,int end){
            this.d=d;pos=off;this.end=end;
            c=next()<<8;c|=next();f=Math.min(c,0x7fff);preload();}
        private int next(){return pos<end?d[pos++]&255:255;}
        private void preload(){while(scount<=24){buffer=(buffer<<8)|next();scount+=8;}}
        private static int ffz(int x){return x>=0xff00?FFZ[x&0xff]+8:FFZ[(x>>8)&0xff];}

        /** One bit in the adaptive context ctx[n]. */
        int bit(byte[] ctx,int n){
            int st=ctx[n]&255;int b=st&1;int z=a+ZpTables.P[st];
            if(z<=f){a=z;return b;}
            int dd=0x6000+((a+z)>>2);if(z>dd)z=dd;
            if(z>c){
                b=1-b;z=0x10000-z;a+=z;c+=z;ctx[n]=(byte)ZpTables.DN[st];
                int sh=ffz(a);scount-=sh;a=0xffff&(a<<sh);c=0xffff&((c<<sh)|((buffer>>scount)&((1<<sh)-1)));
            }else{
                if(a>=ZpTables.M[st])ctx[n]=(byte)ZpTables.UP[st];
                scount--;a=0xffff&(z<<1);c=0xffff&((c<<1)|((buffer>>scount)&1));}
            if(scount<16)preload();
            f=Math.min(c,0x7fff);return b;}
        /** One bit with no context (an even bet). */
        int plain(){return pass(0x8000+(a>>1));}
        /** One bit of the image coders, a slightly different bet. */
        int image(){return pass(0x8000+((a+a+a)>>3));}
        private int pass(int z){
            int b;
            if(z>c){
                b=1;z=0x10000-z;a+=z;c+=z;
                int sh=ffz(a);scount-=sh;a=0xffff&(a<<sh);c=0xffff&((c<<sh)|((buffer>>scount)&((1<<sh)-1)));
            }else{
                b=0;scount--;a=0xffff&(z<<1);c=0xffff&((c<<1)|((buffer>>scount)&1));}
            if(scount<16)preload();
            f=Math.min(c,0x7fff);return b;}
    }

    // ───────────────────────── BZZ (text, directory, palette) ─────────────────────────

    static final class Bzz {
        static byte[] decode(byte[] d,int off,int end){
            Zp zp=new Zp(d,off,end);byte[] ctx=new byte[300];
            java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();
            byte[] data=new byte[0];
            while(true){
                int size=raw(zp,24);
                if(size==0)break;
                if(size>4096*1024)throw new Unsupported("Повреждённые данные DjVu");
                if(data.length<size)data=new byte[size];
                int fshift=0;if(zp.plain()!=0){fshift++;if(zp.plain()!=0)fshift++;}
                int[] mtf=new int[256];for(int i=0;i<256;i++)mtf[i]=i;
                int[] freq=new int[4];int fadd=4;int mtfno=3;int marker=-1;
                for(int i=0;i<size;i++){
                    int ctxid=Math.min(2,mtfno);int off0=0;boolean found=true;
                    if(zp.bit(ctx,off0+ctxid)!=0)mtfno=0;
                    else{off0+=3;
                        if(zp.bit(ctx,off0+ctxid)!=0)mtfno=1;
                        else{off0+=3;
                            int bits=1;int base=2;mtfno=-1;
                            for(;bits<=7;bits++){
                                if(zp.bit(ctx,off0)!=0){mtfno=base+binary(zp,ctx,off0+1,bits);break;}
                                off0+=(1<<bits);base<<=1;}
                            if(mtfno<0){mtfno=256;data[i]=0;marker=i;found=false;}}}
                    if(!found)continue;
                    data[i]=(byte)mtf[mtfno];
                    fadd=fadd+(fadd>>fshift);
                    if(fadd>0x10000000){fadd>>=24;for(int k=0;k<4;k++)freq[k]>>=24;}
                    int fc=fadd;if(mtfno<4)fc+=freq[mtfno];
                    int k=mtfno;
                    for(;k>=4;k--)mtf[k]=mtf[k-1];
                    for(;k>0&&Integer.compareUnsigned(fc,freq[k-1])>=0;k--){mtf[k]=mtf[k-1];freq[k]=freq[k-1];}
                    mtf[k]=data[i]&255;freq[k]=fc;}
                if(marker<1||marker>=size)throw new Unsupported("Повреждённые данные DjVu");
                int[] pos=new int[size];int[] count=new int[256];
                for(int i=0;i<marker;i++){int c=data[i]&255;pos[i]=(c<<24)|(count[c]&0xffffff);count[c]++;}
                for(int i=marker+1;i<size;i++){int c=data[i]&255;pos[i]=(c<<24)|(count[c]&0xffffff);count[c]++;}
                int last=1;for(int i=0;i<256;i++){int t=count[i];count[i]=last;last+=t;}
                int j=0;last=size-1;
                while(last>0){int n=pos[j];int c=n>>>24;data[--last]=(byte)c;j=count[c]+(n&0xffffff);}
                if(j!=marker)throw new Unsupported("Повреждённые данные DjVu");
                out.write(data,0,size-1);}
            return out.toByteArray();}
        private static int raw(Zp zp,int bits){int n=1,m=1<<bits;while(n<m)n=(n<<1)|zp.plain();return n-m;}
        private static int binary(Zp zp,byte[] ctx,int off,int bits){int n=1,m=1<<bits;off--;while(n<m)n=(n<<1)|zp.bit(ctx,off+n);return n-m;}
    }

    // ───────────────────────── JB2: the black-and-white mask ─────────────────────────

    static final class Jb2 {
        private Jb2(){}
        /** A bitmap of one symbol; row 0 is the bottom one. */
        static final class Bm {
            final int w,h;final byte[] px;
            Bm(int w,int h){this.w=w;this.h=h;px=new byte[Math.max(0,w*h)];}
            int get(int r,int c){return r<0||r>=h||c<0||c>=w?0:px[r*w+c];}
            /** The same bitmap without the empty rows and columns around the black. */
            Bm trimmed(){
                int top=-1,bottom=h,left=w,right=-1;
                for(int r=0;r<h;r++)for(int c=0;c<w;c++)if(px[r*w+c]!=0){if(r>top)top=r;if(r<bottom)bottom=r;if(c<left)left=c;if(c>right)right=c;}
                if(top<0)return this;
                if(bottom==0&&left==0&&top==h-1&&right==w-1)return this;
                Bm t=new Bm(right-left+1,top-bottom+1);
                for(int r=0;r<t.h;r++)System.arraycopy(px,(r+bottom)*w+left,t.px,r*t.w,t.w);
                return t;}
        }
        static final class Dict {final List<Bm> shapes=new ArrayList<>();}
        static final class Blit {final Bm bm;final int x,y;Blit(Bm bm,int x,int y){this.bm=bm;this.x=x;this.y=y;}}
        static final class Image {
            final int w,h;final List<Blit> blits=new ArrayList<>();
            Image(int w,int h){this.w=w;this.h=h;}
            /** The mask as one value per pixel, row 0 the bottom one: 0 outside the black, else the colour number+1 (1 without a palette). */
            char[] paint(boolean coloured){
                char[] m=new char[w*h];
                for(int i=0;i<blits.size();i++){
                    Blit b=blits.get(i);
                    for(int r=0;r<b.bm.h;r++){int y=b.y+r;if(y<0||y>=h)continue;
                        for(int c=0;c<b.bm.w;c++){int x=b.x+c;if(x<0||x>=w)continue;
                            if(b.bm.px[r*b.bm.w+c]!=0)m[y*w+x]=(char)(coloured?(i+1):1);}}}
                return m;}
        }

        private static final class Num {
            final byte[] c=new byte[1];Num l,r;
            Num left(){if(l==null)l=new Num();return l;}
            Num right(){if(r==null)r=new Num();return r;}
        }

        private static final int BIG=262142,BIGNEG=-262143;

        private static final class Codec {
            final Zp zp;
            final byte[] direct=new byte[1024],refine=new byte[2048];
            final byte[] offsetType=new byte[1];
            Num recordType,imageSize,symW,symH,inheritSize,hoff,voff,shoff,svoff,symIndex,symHDiff,symWDiff,commentLen,commentOctet,absX,absY;
            Codec(byte[] d,int off,int end){zp=new Zp(d,off,end);reset();}
            void reset(){
                recordType=new Num();imageSize=new Num();symW=new Num();symH=new Num();inheritSize=new Num();
                hoff=new Num();voff=new Num();shoff=new Num();svoff=new Num();symIndex=new Num();symHDiff=new Num();symWDiff=new Num();
                commentLen=new Num();commentOctet=new Num();absX=new Num();absY=new Num();}

            int num(int low,int high,Num n){
                boolean negative=false;int cutoff=0;int phase=1;int range=-1;
                while(range!=1){
                    boolean decision=low>=cutoff||(high>=cutoff&&zp.bit(n.c,0)!=0);
                    n=decision?n.right():n.left();
                    switch(phase){
                        case 1:
                            negative=!decision;
                            if(negative){int t=-low-1;low=-high-1;high=t;}
                            phase=2;cutoff=1;break;
                        case 2:
                            if(!decision){phase=3;range=(cutoff+1)/2;if(range==1)cutoff=0;else cutoff-=range/2;}
                            else cutoff+=cutoff+1;
                            break;
                        default:
                            range/=2;
                            if(range!=1){if(!decision)cutoff-=range/2;else cutoff+=range/2;}
                            else if(!decision)cutoff--;
                            break;}}
                return negative?(-cutoff-1):cutoff;}

            Bm bitmap(int w,int h){
                if(w<0||h<0||(long)w*h>64L*1024*1024)throw new Unsupported("Повреждённые данные DjVu");
                Bm bm=new Bm(w,h);
                for(int i=h-1;i>=0;i--){
                    // windows over the two rows above (already decoded) and the two pixels to the left
                    int r2=(bm.get(i+2,0)<<1)|bm.get(i+2,1);                       // pixels j-1..j+1 of row i+2, for j=0
                    int r1=(bm.get(i+1,0)<<2)|(bm.get(i+1,1)<<1)|bm.get(i+1,2);     // pixels j-2..j+2 of row i+1
                    int r0=0;
                    for(int j=0;j<w;j++){
                        int idx=(r2<<7)|(r1<<2)|r0;
                        int bit=zp.bit(direct,idx);
                        if(bit!=0)bm.px[i*w+j]=1;
                        r2=((r2<<1)&7)|bm.get(i+2,j+2);
                        r1=((r1<<1)&31)|bm.get(i+1,j+3);
                        r0=((r0<<1)&3)|bit;}}
                return bm;}

            Bm refined(int w,int h,Bm m){
                if(w<0||h<0||(long)w*h>64L*1024*1024)throw new Unsupported("Повреждённые данные DjVu");
                Bm c=new Bm(w,h);
                int rowShift=((m.h-1)>>1)-((h-1)>>1),colShift=((m.w-1)>>1)-((w-1)>>1);
                for(int i=h-1;i>=0;i--)for(int j=0;j<w;j++){
                    int idx=(c.get(i+1,j-1)<<10)|(c.get(i+1,j)<<9)|(c.get(i+1,j+1)<<8)|(c.get(i,j-1)<<7);
                    int r=i+rowShift+1,cc=j+colShift;
                    idx|=(m.get(r,cc)<<6)|(m.get(r-1,cc-1)<<5)|(m.get(r-1,cc)<<4)|(m.get(r-1,cc+1)<<3)|(m.get(r-2,cc-1)<<2)|(m.get(r-2,cc)<<1)|m.get(r-2,cc+1);
                    if(zp.bit(refine,idx)!=0)c.px[i*w+j]=1;}
                return c;}

            void comment(){int n=num(0,BIG,commentLen);for(int i=0;i<n;i++)num(0,255,commentOctet);}
        }

        /** Decodes a shared dictionary of symbols (chunk Djbz). */
        static Dict decodeDict(byte[] d,int off,int end,Dict inherited){
            Codec k=new Codec(d,off,end);Dict dict=new Dict();
            int type=k.num(0,11,k.recordType);
            if(type==9){
                int size=k.num(0,BIG,k.inheritSize);
                if(inherited==null)throw new Unsupported("Словарь DjVu ссылается на другой словарь");
                for(int i=0;i<size&&i<inherited.shapes.size();i++)dict.shapes.add(inherited.shapes.get(i));
                type=k.num(0,11,k.recordType);}
            k.num(0,BIG,k.imageSize);k.num(0,BIG,k.imageSize);
            if(k.zp.bit(new byte[1],0)!=0)throw new Unsupported("Повреждённые данные DjVu");
            type=k.num(0,11,k.recordType);
            while(type!=11){
                switch(type){
                    case 2:{int w=k.num(0,BIG,k.symW),h=k.num(0,BIG,k.symH);dict.shapes.add(k.bitmap(w,h).trimmed());break;}
                    case 5:{int i=k.num(0,dict.shapes.size()-1,k.symIndex);int dw=k.num(BIGNEG,BIG,k.symWDiff),dh=k.num(BIGNEG,BIG,k.symHDiff);
                        Bm m=dict.shapes.get(i);dict.shapes.add(k.refined(m.w+dw,m.h+dh,m).trimmed());break;}
                    case 9:k.reset();break;
                    case 10:k.comment();break;
                    default:throw new Unsupported("Неизвестная запись в словаре DjVu");}
                type=k.num(0,11,k.recordType);
                if(type>11)break;}
            return dict;}

        /** Decodes the mask of a page (chunk Sjbz); [shared] is the dictionary it was told to include. */
        static Image decodeImage(byte[] d,int off,int end,Dict shared,int pageW,int pageH){
            Codec k=new Codec(d,off,end);
            int type=k.num(0,11,k.recordType);
            List<Bm> lib=new ArrayList<>();
            if(type==9){
                int size=k.num(0,BIG,k.inheritSize);
                if(shared!=null)for(int i=0;i<size&&i<shared.shapes.size();i++)lib.add(shared.shapes.get(i));
                type=k.num(0,11,k.recordType);}
            int w=k.num(0,BIG,k.imageSize),h=k.num(0,BIG,k.imageSize);
            if(w==0)w=pageW;if(h==0)h=pageH;
            if(k.zp.bit(new byte[1],0)!=0)throw new Unsupported("Повреждённые данные DjVu");
            Image img=new Image(w,h);
            int lastRight=0,firstLeft=-1,firstBottom=h-1;
            int[] base=new int[3];int baseIdx=-1;
            type=k.num(0,11,k.recordType);
            while(type!=11){
                Bm bm=null;boolean show=false,keep=false,absolute=false;
                switch(type){
                    case 1:case 2:case 3:{
                        int bw=k.num(0,BIG,k.symW),bh=k.num(0,BIG,k.symH);bm=k.bitmap(bw,bh);
                        show=type!=2;keep=type!=3;break;}
                    case 4:case 5:case 6:{
                        int i=k.num(0,lib.size()-1,k.symIndex);int dw=k.num(BIGNEG,BIG,k.symWDiff),dh=k.num(BIGNEG,BIG,k.symHDiff);
                        Bm m=lib.get(i);bm=k.refined(m.w+dw,m.h+dh,m);
                        show=type!=5;keep=type!=6;break;}
                    case 7:{int i=k.num(0,lib.size()-1,k.symIndex);bm=lib.get(i);show=true;break;}
                    case 8:{int bw=k.num(0,BIG,k.symW),bh=k.num(0,BIG,k.symH);bm=k.bitmap(bw,bh);show=true;absolute=true;break;}
                    case 9:k.reset();break;
                    case 10:k.comment();break;
                    default:throw new Unsupported("Неизвестная запись в маске DjVu");}
                if(bm!=null){
                    if(show){
                        int x,y;
                        if(absolute){x=k.num(1,w,k.absX);y=k.num(1,h,k.absY)-bm.h;}
                        else{
                            boolean newRow=k.zp.bit(k.offsetType,0)!=0;
                            int dx=k.num(BIGNEG,BIG,newRow?k.hoff:k.shoff),dy=k.num(BIGNEG,BIG,newRow?k.voff:k.svoff);
                            if(newRow){
                                x=firstLeft+dx;y=firstBottom+dy-bm.h+1;firstLeft=x;firstBottom=y;
                                base[0]=base[1]=base[2]=y;
                            }else{
                                x=lastRight+dx;y=median(base)+dy;}
                            baseIdx=(baseIdx+1)%3;base[baseIdx]=y;
                            lastRight=x+bm.w-1;}
                        img.blits.add(new Blit(bm,x,y));}
                    if(keep)lib.add(bm.trimmed());}
                type=k.num(0,11,k.recordType);
                if(type>11)break;}
            return img;}

        private static int median(int[] a){
            if((a[0]>=a[1]&&a[0]<=a[2])||(a[0]<=a[1]&&a[0]>=a[2]))return a[0];
            if((a[1]>=a[0]&&a[1]<=a[2])||(a[1]<=a[0]&&a[1]>=a[2]))return a[1];
            return a[2];}
    }

    // ───────────────────────── IW44: the wavelet pictures ─────────────────────────

    private static final class Iw {
        int w,h;boolean gray;int delay;int cslice;int serialSeen=-1;
        Plane y,cb,cr;

        /** Adds one chunk (BG44, FG44, BM44 or PM44) of the picture. */
        void add(byte[] d,int off,int end){
            if(end-off<2)return;
            int serial=d[off]&255,slices=d[off+1]&255;int data=off+2;
            if(serial==0){
                if(end-off<9)throw new Unsupported("Повреждённая картинка DjVu");
                gray=(d[off+2]&0x80)!=0;
                w=u16(d,off+4);h=u16(d,off+6);delay=d[off+8]&127;data=off+9;
                if(w<=0||h<=0)throw new Unsupported("Картинка DjVu без размеров");
                y=new Plane(w,h);if(!gray){cb=new Plane(w,h);cr=new Plane(w,h);}
            }else if(y==null)return;
            Zp zp=new Zp(d,data,end);
            for(int i=0;i<slices;i++){
                cslice++;
                y.slice(zp);
                if(cb!=null&&cslice>delay){cb.slice(zp);cr.slice(zp);}}}

        /** The picture as RGB, row 0 the bottom one. */
        int[] pixels(){
            short[] ys=y.bytemap();short[] bs=cb!=null?cb.bytemap():null,rs=cr!=null?cr.bytemap():null;
            int fw=y.fullW;int[] out=new int[w*h];
            for(int r=0;r<h;r++)for(int c=0;c<w;c++){
                int i=r*fw+c;int v=norm(ys[i]);
                if(bs==null){int g=127-v;g=g<0?0:g>255?255:g;out[r*w+c]=(g<<16)|(g<<8)|g;}
                else{
                    int b=norm(bs[i]),rr=norm(rs[i]);
                    int t2=rr+(rr>>1),t3=v+128-(b>>2);
                    int R=clamp(v+128+t2),G=clamp(t3-(t2>>1)),B=clamp(t3+(b<<1));
                    out[r*w+c]=(R<<16)|(G<<8)|B;}}
            y=cb=cr=null;
            return out;}
        private static int norm(int v){v=(v+32)>>6;return v<-128?-128:v>=128?127:v;}
        private static int clamp(int v){return v<0?0:v>255?255:v;}
    }

    /** One channel of an IW44 picture: blocks of 32x32 wavelet coefficients, refined slice by slice. */
    private static final class Plane {
        private static final int ZERO=1,ACTIVE=2,NEW=4,UNK=8;
        private static final int[] BAND_FROM={0,1,2,3,4,8,12,16,32,48},BAND_TO={0,1,2,3,7,11,15,31,47,63};
        private static final int[] ZZ_ROW=new int[1024],ZZ_COL=new int[1024];
        static{for(int i=0;i<1024;i++){
            int r=0,c=0;
            for(int k=0;k<5;k++){c|=((i>>(2*k))&1)<<(4-k);r|=((i>>(2*k+1))&1)<<(4-k);}
            ZZ_ROW[i]=r;ZZ_COL[i]=c;}}

        final int w,h,bw,bh,fullW,fullH;
        short[] coef;
        final int[] quantLo={0x004000,0x008000,0x008000,0x010000,0x010000,0x010000,0x010000,0x010000,0x010000,0x010000,0x010000,0x010000,0x020000,0x020000,0x020000,0x020000};
        final int[] quantHi={0,0x020000,0x020000,0x040000,0x040000,0x040000,0x080000,0x040000,0x040000,0x080000};
        int band;
        final int[] bucketState=new int[16];final int[][] coeffState=new int[16][16];int blockState;
        final byte[] ctxBucket=new byte[1],ctxCoef=new byte[80],ctxActivate=new byte[16],ctxIncrease=new byte[1];

        Plane(int w,int h){
            this.w=w;this.h=h;bw=(w+31)/32;bh=(h+31)/32;fullW=bw*32;fullH=bh*32;
            if((long)bw*bh*1024>200L*1024*1024)throw new Unsupported("Картинка DjVu слишком велика");
            coef=new short[bw*bh*1024];}

        private boolean nullSlice(){
            if(band==0){
                boolean isNull=true;
                for(int i=0;i<16;i++){int t=quantLo[i];coeffState[0][i]=ZERO;if(t>0&&t<0x8000){coeffState[0][i]=UNK;isNull=false;}}
                return isNull;}
            int t=quantHi[band];return !(t>0&&t<0x8000);}

        private void finishSlice(){
            quantHi[band]>>=1;
            if(band==0)for(int i=0;i<16;i++)quantLo[i]>>=1;
            if(++band==10)band=0;}

        void slice(Zp zp){
            if(!nullSlice()){
                for(int b=0;b<bw*bh;b++){
                    int base=b*1024;
                    flags(base);
                    if(blockBand(zp)){buckets(zp,base);newlyActive(zp,base);}
                    previouslyActive(zp,base);}}
            finishSlice();}

        private void flags(int base){
            blockState=0;int from=BAND_FROM[band],to=BAND_TO[band];
            if(band!=0){
                int boff=0;
                for(int j=from;j<=to;j++,boff++){
                    int st=0;
                    for(int k=0;k<16;k++){coeffState[boff][k]=coef[base+(j<<4)+k]==0?UNK:ACTIVE;st|=coeffState[boff][k];}
                    bucketState[boff]=st;blockState|=st;}
            }else{
                int st=0;
                for(int k=0;k<16;k++){
                    if(coeffState[0][k]!=ZERO)coeffState[0][k]=coef[base+k]==0?UNK:ACTIVE;
                    st|=coeffState[0][k];}
                bucketState[0]=st;blockState|=st;}}

        private boolean blockBand(Zp zp){
            int count=BAND_TO[band]-BAND_FROM[band]+1;
            if(count<16||(blockState&ACTIVE)!=0)blockState|=NEW;
            else if((blockState&UNK)!=0){if(zp.bit(ctxBucket,0)!=0)blockState|=NEW;}
            return (blockState&NEW)!=0;}

        private void buckets(Zp zp,int base){
            int boff=0;
            for(int i=BAND_FROM[band];i<=BAND_TO[band];i++,boff++){
                if((bucketState[boff]&UNK)==0)continue;
                int n=0;
                if(band!=0){
                    int t=4*i;
                    for(int j=t;j<t+4;j++)if(coef[base+j]!=0)n++;
                    if(n==4)n--;}
                if((blockState&ACTIVE)!=0)n|=4;
                if(zp.bit(ctxCoef,n+band*8)!=0)bucketState[boff]|=NEW;}}

        private void newlyActive(Zp zp,int base){
            int boff=0;int step=quantHi[band];
            for(int i=BAND_FROM[band];i<=BAND_TO[band];i++,boff++){
                if((bucketState[boff]&NEW)==0)continue;
                int shift=(bucketState[boff]&ACTIVE)!=0?8:0;
                int np=0;
                for(int j=0;j<16;j++)if((coeffState[boff][j]&UNK)!=0)np++;
                for(int j=0;j<16;j++){
                    if((coeffState[boff][j]&UNK)==0)continue;
                    int ip=Math.min(7,np);
                    if(zp.bit(ctxActivate,shift+ip)!=0){
                        int sign=zp.image()!=0?-1:1;np=0;
                        if(band==0)step=quantLo[j];
                        coef[base+(i<<4)+j]=(short)(sign*(step+(step>>1)-(step>>3)));}
                    if(np!=0)np--;}}}

        private void previouslyActive(Zp zp,int base){
            int boff=0;int step=quantHi[band];
            for(int i=BAND_FROM[band];i<=BAND_TO[band];i++,boff++){
                for(int j=0;j<16;j++){
                    if((coeffState[boff][j]&ACTIVE)==0)continue;
                    if(band==0)step=quantLo[j];
                    int idx=base+(i<<4)+j;int c=coef[idx];int abs=Math.abs(c);int des;
                    if(abs<=3*step){des=zp.bit(ctxIncrease,0);abs+=step>>2;}
                    else des=zp.image();
                    if(des!=0)abs+=step>>1;else abs+=-step+(step>>1);
                    coef[idx]=(short)(c<0?-abs:abs);}}}

        /** The pixels (row 0 first), after the inverse wavelet transform. */
        short[] bytemap(){
            short[] m=new short[fullW*fullH];
            for(int r=0;r<bh;r++)for(int c=0;c<bw;c++){
                int base=(r*bw+c)*1024;
                for(int i=0;i<1024;i++)m[(ZZ_ROW[i]+(r<<5))*fullW+ZZ_COL[i]+(c<<5)]=coef[base+i];}
            coef=null;
            inverse(m);
            return m;}

        private void inverse(short[] m){
            for(int s=16,sd=4;s!=0;s>>=1,sd--){
                lift(m,w,1,fullW,(h-1)>>sd,s,sd);      // every s-th column, walking down it
                lift(m,h,fullW,1,(w-1)>>sd,s,sd);}}    // every s-th row, walking along it

        /** One lifting pass (undoing the wavelet step) over every s-th line; [limit] lines, [kmax] the last sample of a line. */
        private static void lift(short[] m,int limit,int lineStride,int alongStride,int kmax,int s,int sd){
            int border=kmax-3;int step=alongStride<<sd;
            for(int i=0;i<limit;i+=s){
                int base=i*lineStride;
                int prev1=0,next1=0,prev3,next3=1>kmax?0:m[base+step];
                for(int k=0;k<=kmax;k+=2){
                    prev3=prev1;prev1=next1;next1=next3;
                    next3=k+3>kmax?0:m[base+(k+3)*step];
                    int a=prev1+next1,c=prev3+next3;
                    m[base+k*step]-=((a<<3)+a-c+16)>>5;}
                if(kmax<1)continue;
                int k=1;
                prev1=m[base+(k-1)*step];
                if(k+1<=kmax){next1=m[base+(k+1)*step];m[base+k*step]+=(prev1+next1+1)>>1;}
                else m[base+k*step]+=prev1;
                if(border>=3)next3=m[base+(k+3)*step];
                for(k=3;k<=border;k+=2){
                    prev3=prev1;prev1=next1;next1=next3;
                    next3=m[base+(k+3)*step];
                    int a=prev1+next1;
                    m[base+k*step]+=((a<<3)+a-(prev3+next3)+8)>>4;}
                for(;k<=kmax;k+=2){
                    prev1=next1;next1=next3;next3=0;
                    if(k+1<=kmax)m[base+k*step]+=(prev1+next1+1)>>1;
                    else m[base+k*step]+=prev1;}}}
    }
}
