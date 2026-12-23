import java.io.*;
import java.util.*;
import java.util.jar.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/** Resolve actual referenced members on the production classpath, including lambda handles. */
public class CheckLinks {
    static final Map<String, ClassNode> classes = new HashMap<>();
    static final Set<String> unresolved = new TreeSet<>();
    static int checked;

    static ClassNode load(String name) {
        if (name == null) return null;
        return classes.computeIfAbsent(name, key -> {
            try (InputStream is = CheckLinks.class.getClassLoader().getResourceAsStream(key + ".class")) {
                if (is == null) return null;
                ClassNode type = new ClassNode();
                new ClassReader(is).accept(type, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                return type;
            } catch (IOException ex) { throw new UncheckedIOException(ex); }
        });
    }

    static boolean resolves(String owner, String name, String desc, Set<String> seen) {
        if (!seen.add(owner)) return false;
        ClassNode c = load(owner);
        if (c == null) return false;
        if (desc.startsWith("(")) {
            if (c.methods.stream().anyMatch(m -> name.equals(m.name) && desc.equals(m.desc))) return true;
        } else if (c.fields.stream().anyMatch(f -> name.equals(f.name) && desc.equals(f.desc))) return true;
        if (name.equals("<init>")) return false;
        if (resolves(c.superName,name,desc,seen)) return true;
        for (String itf : c.interfaces) if (resolves(itf,name,desc,seen)) return true;
        return false;
    }

    static void verify(String caller, String owner, String name, String desc) {
        if (!owner.startsWith("net/minecraft/") && !owner.startsWith("cn/materialstockpile/")
                && !owner.startsWith("fi/dy/") && !owner.startsWith("net/fabricmc/")
                && !owner.startsWith("com/mojang/")) return;
        checked++;
        if (!resolves(owner, name, desc, new HashSet<>()))
            unresolved.add(caller+" -> "+owner+"."+name+desc);
    }

    public static void main(String[] args) throws Exception {
        try (JarFile jar = new JarFile(args[0])) {
            for (String entry : jar.stream().map(JarEntry::getName).filter(e -> e.endsWith(".class")).toList()) {
                ClassNode c = load(entry.substring(0,entry.length()-6));
                for (MethodNode method : c.methods) for (var x : method.instructions) {
                    String caller = c.name + "." + method.name;
                    if (x instanceof MethodInsnNode m) verify(caller,m.owner,m.name,m.desc);
                    if (x instanceof FieldInsnNode f) verify(caller,f.owner,f.name,f.desc);
                    if (x instanceof InvokeDynamicInsnNode dyn) for (Object arg : dyn.bsmArgs) {
                        if (arg instanceof Handle h) verify(caller,h.getOwner(),h.getName(),h.getDesc());
                    }
                }
            }
        }
        unresolved.forEach(System.err::println);
        System.out.println("Member references checked: "+checked+", missing: "+unresolved.size());
        if (!unresolved.isEmpty() || checked == 0) throw new AssertionError();
    }
}
