package cn.materialstockpile.client;

import cn.materialstockpile.net.Board;
import cn.materialstockpile.net.ListBatches;
import com.google.gson.JsonParser;
import java.util.HashSet;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import org.joml.Matrix4f;

/** 仅使用游戏数学类和筛选代码，不启动渲染器。 */
public final class VerifyHighlight {
    private static int checks;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("highlight check " + (checks + 1));
        ++checks;
    }

    public static void main(String... args) {
        var ids = new HashSet<String>();
        for (int i = 0; i < 6000; i++) ids.add("minecraft:stone_" + i);
        var selection = new WarehouseHighlight.Selection("task", true, ids);
        ids.clear();
        String request = selection.request(31);
        var message = JsonParser.parseString(request).getAsJsonObject();
        check(message.get("op").getAsString().equals("locate"));
        check(message.getAsJsonArray("items").size() == 6000);
        check(request.length() > 32000 && ListBatches.plan(request, true).equals(java.util.List.of(request)));
        check(selection.accepts(message, 31));
        check(!selection.accepts(message, 32));
        message.addProperty("list", "block");
        check(!selection.accepts(message, 31));
        message.addProperty("list", "fill");
        message.addProperty("id", "another");
        check(!selection.accepts(message, 31));

        var board = new Board();
        board.id = "task";
        board.fillRegion = new Board.Region(true, "minecraft:overworld", new int[]{-17,60,-1,17,70,15}, true, 100);
        var region = new WarehouseHighlight.Region(board,true);
        check(region.matches(board, "minecraft:overworld", true));
        check(!region.matches(board, "minecraft:overworld", false));
        var coords = JsonParser.parseString("[[-17,60,-1],[-17,60,-1],[17,70,15],[0,70,16],[0,59,0],[0,61,0],[],null]").getAsJsonArray();
        var grouped = region.index(coords);
        check(grouped.size() == 3);
        var northwest = grouped.get(WarehouseHighlight.chunkKey(-2,-1));
        check(northwest.size() == 1 && northwest.contains(new BlockPos(-17,60,-1)));
        check(grouped.get(WarehouseHighlight.chunkKey(1,0)).contains(new BlockPos(17,70,15)));
        check(region.index(new com.google.gson.JsonArray()).isEmpty());

        var frustum = new Frustum(new Matrix4f(), new Matrix4f().perspective(1.5F,1F,0.1F,100F));
        frustum.prepare(100, 64, 200);
        check(frustum.isVisible(new WarehouseHighlight.Outline(new BlockPos(100,64,190)).bounds()));
        check(!frustum.isVisible(new WarehouseHighlight.Outline(new BlockPos(100,64,210)).bounds()));
        check(!frustum.isVisible(new WarehouseHighlight.Outline(new BlockPos(130,64,190)).bounds()));
        WarehouseHighlight.select(board, true, selection.items());
        check(WarehouseHighlight.positions().isEmpty());
        WarehouseHighlight.clear();
        WarehouseHighlight.accept(message);
        check(WarehouseHighlight.positions().isEmpty());
        System.out.println("PASS " + checks + " highlight checks");
    }
}
