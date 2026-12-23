import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import net.fabricmc.tinyremapper.*;

public class MapJar {
    public static void main(String[] args) throws Exception {
        var tr = TinyRemapper.newRemapper().withMappings(
                TinyUtils.createTinyMappingProvider(Path.of(args[2]), args[3], args[4]))
                .ignoreConflicts(true).threads(3).build();
        try (var source = new ZipFile(args[0]);
             var out = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(args[1]))))) {
            out.setLevel(2);
            var resources = source.entries();
            while (resources.hasMoreElements()) {
                var e = resources.nextElement();
                String name = e.getName();
                if (e.isDirectory() || name.endsWith(".class") || name.startsWith("META-INF/")) continue;
                out.putNextEntry(new ZipEntry(name));
                try(var stream = source.getInputStream(e)) { stream.transferTo(out); }
                out.closeEntry();
            }
            for (int i = 5; i < args.length; i++) tr.readClassPath(Path.of(args[i]));
            tr.readInputs(Path.of(args[0]));
            tr.apply((name, bytes) -> {
                synchronized(out) {
                    try {
                        var e = new ZipEntry(name+".class");
                        e.setTime(0);
                        out.putNextEntry(e);
                        out.write(bytes);
                        out.closeEntry();
                    } catch (IOException ex) {throw new UncheckedIOException(ex);}
                }
            });
        } finally {tr.finish();}
    }
}
