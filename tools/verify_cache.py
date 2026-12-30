"""Standalone BoardCache checks. Run with JDK 25 and the Gson library used by Minecraft."""
from pathlib import Path
import os
import subprocess
from tempfile import TemporaryDirectory
import sys
if len(sys.argv) != 2:
    raise SystemExit("usage: python tools/verify_cache.py path/to/gson.jar")
gson=Path(sys.argv[1]).resolve(strict=True)
src=Path(__file__).resolve().parents[1]/'src/main/java/cn/materialstockpile'
jdk=Path(os.environ['JAVA_HOME'])/'bin'
stubs={
'ClientOps.java':'''package cn.materialstockpile.net;
public class ClientOps {
    public static String select(String id){return id;}
    public static String hello(String id,long rev,long cat){return id+":"+rev+":"+cat;}
}''',
'Minecraft.java':'''package net.minecraft.client;
public class Minecraft {
    public static final Minecraft mc = new Minecraft();
    public static Minecraft getInstance(){ return mc; }
    public Player player;
    public static class Player {
        public String name;
        public int accesses;
        public final net.minecraft.world.Container inventory = new net.minecraft.world.Container();
        public Player(String name) { this.name = name; }
        public Player getName(){ return this; }
        public String getString(){ return name; }
        public net.minecraft.world.Container getInventory(){ accesses++; return inventory; }
    }
}''',
'Container.java':'''package net.minecraft.world;
public class Container {
    public int version, count;
    public int getTimesChanged(){return version;}
}''',
'ContainerCounter.java':'''package cn.materialstockpile.server;
import java.util.*;
public class ContainerCounter {
    public record Filter(Set<String> tracked, Set<String> exact) {}
    public static void countMatching(net.minecraft.world.Container inv,Map<String,Integer> out,Filter match){
        if (match.tracked().contains("minecraft:stone")) out.put("minecraft:stone",inv.count);
    }
}''',
'ClientConfig.java':'''package cn.materialstockpile.client;
public class ClientConfig {
    public boolean countCarried = true;
    private static final ClientConfig INSTANCE = new ClientConfig();
    public static ClientConfig get(){return INSTANCE;}
}
class HudFillIcons { static void clear(){} }
class WarehouseHighlight { static int replies; static void accept(com.google.gson.JsonObject root){replies++;} }
class NetRoute { static int requests; static void send(String id){requests++;} }''',
'CacheTest.java':r'''package cn.materialstockpile.client;
import net.minecraft.client.Minecraft;
import cn.materialstockpile.net.Board;
import cn.materialstockpile.net.BoardSync;
import java.util.List;
public class CacheTest {
    private static void verify(int n, String message) {
        var r=BoardCache.board().fillRows.getFirst();
        if(r.got()!=n || r.stored()!=3 || r.carried()!=n-3) throw new AssertionError(message+" "+r);
        if(BoardCache.warehouseTargets().get("minecraft:stone")!=5) throw new AssertionError("warehouse target");
        System.out.println("[PASS] "+message);
    }
    public static void main(String[] args){
        var mc=Minecraft.mc;
        var alex=new Minecraft.Player("Alex");
        var steve=new Minecraft.Player("Steve");
        var task="{\"id\":\"a\",\"fill\":[[\"minecraft:stone\",8,3,[[\"Alex\",5]]]]}";
        var released=task.replace("Alex","Other");
        BoardCache.acceptFromServer(task);
        verify(3,"no player yet");
        mc.player=steve;
        steve.inventory.count=1043;
        BoardCache.refreshCarried(true);
        verify(3,"viewer excluded");
        if(steve.accesses!=0) throw new AssertionError("viewer inventory was read");
        alex.inventory.count=5;
        mc.player=alex;
        BoardCache.refreshCarried(false);
        verify(8,"identity switch applies own claim without version change");
        BoardCache.acceptFromServer(released);
        verify(3,"release clears the carried view");
        int reads=alex.accesses;
        BoardCache.refreshCarried(true);
        BoardCache.refreshCarried(false);
        if(alex.accesses!=reads) throw new AssertionError("read after release");
        BoardCache.acceptFromServer(task.replace("Alex\","+5,"Alex\","+2));
        verify(5,"partial claim with same inventory version");
        BoardCache.acceptFromServer(task);
        verify(8,"full claim with same inventory version");
        var current=BoardCache.board();
        BoardCache.acceptFromServer(new String(task));
        if(BoardCache.board()!=current) throw new AssertionError("unnecessary rebuild");
        verify(8,"identical packet reuses view");
        alex.inventory.count=4;
        BoardCache.acceptFromServer(task);
        verify(7,"identical packet still reconciles inventory");
        alex.inventory.count=1043;
        BoardCache.refreshCarried(true);
        current=BoardCache.board();
        alex.inventory.count=202;
        alex.inventory.version++;
        BoardCache.refreshCarried(false);
        if(BoardCache.board()!=current) throw new AssertionError("above cap rebuilt view");
        verify(8,"excess items do not invalidate the sorted list");
        BoardCache.acceptFromServer("{\"id\":\"broken\",\"fill\":[[\"minecraft:stone\",8,2],[\"minecraft:apple\",\"invalid\"]]}");
        if(BoardCache.board()!=current || !"a".equals(BoardCache.selectedId())) throw new AssertionError("partial packet replaced board");
        verify(8,"broken row never replaces complete snapshot");
        BoardCache.acceptFromServer("{\"kind\":\"unknown\"}");
        verify(8,"unexpected packet leaves board untouched");
        alex.inventory.count=5;
        ClientConfig.get().countCarried=false;
        BoardCache.refreshCarried(false);
        verify(3,"config off");
        ClientConfig.get().countCarried=true;
        BoardCache.refreshCarried(false);
        verify(8,"config on");
        alex.inventory.count=2;
        alex.inventory.version++;
        BoardCache.refreshCarried(false);
        verify(5,"inventory changed");
        alex.inventory.count=1;
        BoardCache.refreshCarried(true);
        verify(4,"periodic reconciliation");
        mc.player=steve;
        BoardCache.refreshCarried(false);
        verify(3,"switch to non-claimant resets prior view");
        if(steve.accesses!=0) throw new AssertionError("viewer inventory was read");
        mc.player=alex;
        BoardCache.acceptFromServer(task);
        BoardCache.select("b");
        if(BoardCache.hasBoard()) throw new AssertionError("old board");
        BoardCache.acceptFromServer(released.replace("\"a\"","\"b\""));
        verify(3,"other task does not inherit prior claim");
        BoardCache.select("b");
        BoardCache.acceptFromServer(released.replace("\"a\"","\"b\""));
        verify(3,"reselecting same task after reset restores cached data");
        BoardCache.clear();
        BoardCache.acceptFromServer(released.replace("\"a\"","\"b\""));
        verify(3,"reconnect with identical packet restores state");
        BoardCache.clear();
        if(BoardCache.hasBoard() || BoardCache.serverSeen()) throw new AssertionError("disconnect");
        System.out.println("[PASS] disconnect clears task");
        String dual = task.replace("{\"id\":\"a\",", "{\"id\":\"a\",\"pageRegions\":true,"
                +"\"hasBox\":true,\"dim\":\"minecraft:overworld\",\"box\":[1,64,1,2,65,2],"
                +"\"fillRegion\":{\"hasBox\":true,\"dim\":\"minecraft:the_nether\","
                +"\"box\":[10,60,1,11,60,1],\"scan\":42,\"loaded\":false},");
        alex.inventory.count=2;
        BoardCache.acceptFromServer(dual);
        if (!BoardCache.board().supportsRegions || !BoardCache.board().separateRegions()
                || BoardCache.board().region(false).box()[0]!=1 || BoardCache.board().region(true).scanPercent()!=42
                || BoardCache.board().region(true).loaded()) throw new AssertionError("region state");
        verify(5,"dual region status retained when own inventory is applied");
        BoardCache.setFillPage(true);
        BoardCache.acceptFromServer(dual.replace("\"scan\":42","\"scan\":100").replace("\"loaded\":false","\"loaded\":true"));
        if (!BoardCache.fillPageSelected() || !BoardCache.board().region(true).loaded()
                || BoardCache.board().region(true).scanPercent()!=100) throw new AssertionError("status refresh");
        verify(5,"fill region became loaded without changing tab or items");
        BoardCache.select("b");
        BoardCache.acceptFromServer(task.replace("\"a\"","\"b\""));
        if (BoardCache.fillPageSelected() || BoardCache.board().supportsRegions || BoardCache.board().separateRegions())
            throw new AssertionError("task leaked");
        verify(5,"legacy task has no separate region and starts on building tab");
        BoardCache.select("a");
        BoardCache.acceptFromServer(dual);
        if (!BoardCache.fillPageSelected() || BoardCache.board().region(true).box()[0]!=10)
            throw new AssertionError("restore tab");
        verify(5,"returning to the task restores selected fill region");
        BoardCache.clear();
        BoardCache.acceptFromServer(dual);
        if (BoardCache.fillPageSelected()) throw new AssertionError("tab survived disconnect");
        verify(5,"disconnect resets current tab");
        BoardCache.clear();
        var large = new cn.materialstockpile.net.Board();
        large.id = "large";
        for (int i=0;i<6000;i++) {
            large.rows.add(new cn.materialstockpile.net.Board.Row("a"+i,10,3,null));
            large.fillRows.add(new cn.materialstockpile.net.Board.Row("b"+i,6,3,null));
        }
        BoardCache.acceptFromServer(large.toJson());
        var board=BoardCache.board();
        var stats=BoardCache.summary(board);
        if (stats.kinds().total()!=12000 || stats.kinds().missing()!=12000
                || stats.totalNeed()!=60000 || stats.totalMissing()!=42000
                || stats.fillTotalNeed()!=36000 || stats.fillTotalMissing()!=18000)
            throw new AssertionError("totals");
        System.out.println("[PASS] 6000 building + 6000 fill rows have correct totals");
        class Visits extends java.util.AbstractList<cn.materialstockpile.net.Board.Row> {
            int reads=0;
            final java.util.List<cn.materialstockpile.net.Board.Row> source;
            Visits(java.util.List<cn.materialstockpile.net.Board.Row> rows) {source=rows;}
            public int size() {return source.size();}
            public cn.materialstockpile.net.Board.Row get(int i){reads++;return source.get(i);}
        }
        var builds=new Visits(board.rows);
        var fills=new Visits(board.fillRows);
        board.rows=builds;
        board.fillRows=fills;
        for(int frame=0;frame<100;frame++){
            if(BoardCache.summary(board)!=stats || BoardCache.summary(board).progress()!=0.3
                    || BoardCache.summary(board).fillProgress()!=0.5
                    || BoardCache.kinds(board).total()!=12000) throw new AssertionError("cache");
        }
        if (builds.reads+fills.reads!=0) throw new AssertionError("rows visited on cached lookup");
        System.out.println("[PASS] 100 unchanged progress and summary lookups, zero material row reads");
        if (board.progress()!=0.3 || board.fillProgress()!=0.5
                || board.totalNeed()-board.totalMissing()!=18000 || board.totalNeed()!=60000
                || board.totalMissing()!=42000 || board.totalMissing()==0
                || board.fillTotalNeed()-board.fillTotalMissing()!=18000 || board.fillTotalNeed()!=36000
                || board.fillTotalMissing()!=18000 || board.fillTotalMissing()==0
                || builds.reads+fills.reads !=84000) throw new AssertionError("control");
        System.out.println("[PASS] original uncached summary expression visits 84000 rows for 6000+6000");
        BoardCache.clear();
        var src = Board.fromJson(dual);
        src.rows.add(new Board.Row("minecraft:emerald",5,1,null));
        src.fillSamples.put("minecraft:stone","test");
        src.ignored.add("minecraft:emerald");
        BoardCache.acceptFromServer("{\"kind\":\"tasks\",\"rev\":11,\"tasks\":[]}");
        BoardCache.acceptFromServer(BoardSync.full(src, 15));
        if (!"a:15:11".equals(BoardCache.hello())) throw new AssertionError("handshake");
        verify(5,"initial handshake includes both revisions");
        var dst = Board.fromJson(src.toJson());
        dst.fillRows.set(0, new Board.Row("minecraft:stone",8,3,List.of(new Board.Claim("Alex",5,4))));
        dst.ignored.clear();
        dst.fillSamples.clear();
        dst.fillRegion = null;
        dst.scanPercent = 78;
        String update = BoardSync.delta(src,15,dst,16);
        BoardCache.acceptFromServer(update);
        if (!"a:16:11".equals(BoardCache.hello()) || BoardCache.board().separateRegions()
                || !BoardCache.board().fillSamples.isEmpty() || !BoardCache.board().ignored.isEmpty()
                || BoardCache.board().scanPercent!=78 || BoardCache.board().fillRows.getFirst().deliveredBy("Alex")!=4)
            throw new AssertionError("row delta and deleted header");
        verify(4,"patch merges delivery, redoes own bag and removes obsolete fields");
        var cached = BoardCache.board();
        BoardCache.acceptFromServer(update);
        BoardCache.acceptFromServer(BoardSync.full(src,15));
        BoardCache.acceptFromServer("{\"kind\":\"current\"}");
        BoardCache.acceptFromServer("{\"kind\":\"locations\"}");
        if (cached!=BoardCache.board() || WarehouseHighlight.replies!=1) throw new AssertionError("stale/locations");
        verify(4,"duplicate delta, stale snapshot, heartbeat and locations do not replace current view");
        int requests = NetRoute.requests;
        String gap = BoardSync.delta(src,17,dst,18);
        BoardCache.acceptFromServer(gap);
        BoardCache.acceptFromServer(gap);
        if (NetRoute.requests!=requests+1 || !"a:0:11".equals(BoardCache.hello()) || cached!=BoardCache.board())
            throw new AssertionError("missed patch");
        verify(4,"version gap requests one repair without destroying current view");
        BoardCache.acceptFromServer(BoardSync.full(src,19));
        if (!"a:19:11".equals(BoardCache.hello())) throw new AssertionError("repair");
        verify(5,"full snapshot repairs version gap");
        src.id = "older";
        BoardCache.acceptFromServer(BoardSync.full(src,6));
        if (!"older:6:11".equals(BoardCache.hello())) throw new AssertionError("fallback to older task");
        verify(5,"deleting a task can fall back to another older snapshot");
        BoardCache.clear();
        if (!":0:0".equals(BoardCache.hello())) throw new AssertionError("disconnect versions");
        System.out.println("[PASS] disconnect clears both revisions");
    }
}'''}
with TemporaryDirectory() as tmp:
    target=Path(tmp)
    for name,code in stubs.items():
        (target/name).write_text(code, encoding="utf8")
    files=[src/(s+'.java') for s in ['client/BoardCache','client/CarriedInventory','net/Board','net/BoardSync','net/TaskList','util/CollectDemand']]
    subprocess.run([jdk/'javac','-encoding','UTF-8','-cp',gson,'-d',target,*files,*[target/name for name in stubs]],check=True,cwd=target)
    log=subprocess.check_output([jdk/'java','-cp',str(target)+os.pathsep+str(gson),'cn.materialstockpile.client.CacheTest'],cwd=target,text=True)
    print(log,end="")
