import java.nio.file.*;
import java.io.*;
import java.util.zip.ZipFile;
import net.fabricmc.mappingio.MappingReader;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
public class JoinMappings {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        var named = new MemoryMappingTree();
        MappingReader.read(dir.resolve("official.txt"), named);
        var inter = new MemoryMappingTree();
        try(var zip = new ZipFile(dir.resolve("intermediary.jar").toFile());
            var stream = new InputStreamReader(zip.getInputStream(zip.getEntry("mappings/mappings.tiny")), "UTF-8")) {
            MappingReader.read(stream, inter);
        }
        try (var writer = Files.newBufferedWriter(dir.resolve("joined.tiny"))) {
            writer.write("tiny\t2\t0\tofficial\tintermediary\tnamed\n");
            for (var c : named.getClasses()) {
                var obf = c.getDstName(0);
                var ic = inter.getClass(obf);
                writer.write("c\t"+obf+"\t"+(ic==null || ic.getDstName(0)==null ? obf : ic.getDstName(0))+"\t"+c.getSrcName()+"\n");
                for (var m : c.getMethods()) {
                    String desc = m.getDstDesc(0), name = m.getDstName(0);
                    var im = ic==null ? null : ic.getMethod(name,desc);
                    writer.write("\tm\t"+desc+"\t"+name+"\t"+(im==null || im.getDstName(0)==null ? name : im.getDstName(0))+"\t"+m.getSrcName()+"\n");
                }
                for (var f : c.getFields()) {
                    String desc = f.getDstDesc(0), name = f.getDstName(0);
                    var im = ic==null ? null : ic.getField(name,desc);
                    writer.write("\tf\t"+desc+"\t"+name+"\t"+(im==null || im.getDstName(0)==null ? name : im.getDstName(0))+"\t"+f.getSrcName()+"\n");
                }
            }
        }
    }
}
