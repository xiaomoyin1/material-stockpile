"""Offline Windows universal build. See README.md for dependency layout."""
from pathlib import Path
import os, sys, subprocess as sp, io, zipfile as z, json, shutil, tempfile
proj=Path(__file__).resolve().parents[1]
root=proj/'build'/'universal'
legacy=root
jdk=Path(os.environ['JAVA_HOME'])/'bin'
tools=list((proj/'deps/tools').glob('*.jar'))

def cp(a):return os.pathsep.join(str(b) for b in a)
java=[jdk/'java.exe','-XX:ActiveProcessorCount=3','-Xmx1300m','-Dfile.encoding=UTF-8']
def call(cmd,d,log):
    with open(d/log,'wb') as out:
        if sp.run([str(x) for x in cmd],cwd=d,stdout=out,stderr=sp.STDOUT).returncode:raise RuntimeError((d.name,log))
def remap(d,a,b,src,dst,*libs):
    call([*java,'-cp',cp([root,*tools]),'MapJar',a+'.jar',d/(b+'.jar'),'names.tiny',src,dst,*libs],d,b+'.log')
def prepare(v):
    d=legacy/v
    try:
        if all((d/f).exists() for f in ('complete','runtime.jar','mojang.jar','moddeps.jar','names.tiny')):return
        if not all((d/f).exists() for f in ['vanilla.jar','official.txt','intermediary.jar','litematica.jar','malilib.jar','fabric-api.jar']):raise FileNotFoundError('Missing input in '+str(d))
        print(v,'start')
        call([*java,'-cp',cp([root,*tools]),'JoinMappings',d],d,'join.log')
        shutil.copyfile(d/'joined.tiny',d/'names.tiny')
        with z.ZipFile(d/'intermediary.jar') as zi:(d/'inter.tiny').write_bytes(zi.read('mappings/mappings.tiny'))
        call([*java,'-cp',cp([root,*tools]),'MapJar','vanilla.jar',d/'runtime.jar','inter.tiny','official','intermediary'],d,'runtime.log')
        remap(d,'runtime','mojang','intermediary','named')
        with z.ZipFile(d/'remapdeps.jar','w',z.ZIP_DEFLATED) as out:
            def add(f):
                with z.ZipFile(f) as zi:
                    for n in zi.namelist():
                        if n.endswith('.class') and not n.startswith('META-INF/') and n not in out.NameToInfo:out.writestr(n,zi.read(n))
            for mod in ('malilib','litematica'):add(d/(mod+'.jar'))
            with z.ZipFile(d/'fabric-api.jar') as f:
                for n in f.namelist():
                    if n.endswith('.jar'):add(io.BytesIO(f.read(n)))
        remap(d,'remapdeps','moddeps','intermediary','named','runtime.jar')
        (d/'complete').touch()
        print(v,'complete')
    except Exception:raise

def read(f):return f.read_text(encoding='utf-8-sig').strip()
def write(f,s):f.parent.mkdir(parents=True,exist_ok=True);f.write_text(s,encoding='utf8',newline='\n')

def compilejava(d,out,paths,files,j=21,log="compile.log"):
    out.mkdir(exist_ok=True)
    params=["--release",str(j),"-encoding","UTF-8","-proc:none","-Xmaxerrs","300","-d",out,"-cp",cp(paths),*files]
    file=d/(log+'.args')
    write(file,'\n'.join('"'+str(x).replace('\\','/')+'"' for x in params))
    call([jdk/'javac.exe','-J-XX:ActiveProcessorCount=3','-J-Dfile.encoding=UTF-8','-J-Duser.language=en','-J-Dstderr.encoding=UTF-8','@'+file.name],d,log)
def sources(tag):
    render = 'render121' if tag=='21' else 'render'+('261' if tag=='2612' else tag)
    return [f for part in ['main',render,'gui264' if tag=='264' else 'gui261to263','mc2612' if tag in ('261','2612','21') else 'mc262'] for f in (proj/'src'/part).rglob('*.java')]
def adapt(d,files):
    import re
    n=int(d.name.split('.')[2]) if d.name.count('.')==2 else 0
    result=[]
    for f in files:
        if n<=4 and f.name=='WarehouseRenderer.java':
            f=proj/'src/render121old/java/cn/materialstockpile/client/WarehouseRenderer.java'
        s=read(f)
        def sub(a,b):
            nonlocal s
            s=s.replace(a,b)
        if f.name=='WarehouseRenderer.java':
            if 2 <= n <= 4:
                sub('net.minecraft.client.renderer.GameRenderer::getPositionColorShader',
                    'net.minecraft.client.renderer.CoreShaders.POSITION_COLOR')
            if n==5:
                sub('net.minecraft.client.renderer.RenderBuffers buffers','net.minecraft.client.renderer.FogParameters fog, net.minecraft.client.renderer.RenderBuffers buffers')
                sub('() -> "Stockpile containers", MaLiLibPipelines.DEBUG_LINES_MASA_SIMPLE_NO_DEPTH_NO_CULL',
                    'MaLiLibPipelines.DEBUG_LINES_MASA_SIMPLE_NO_DEPTH_NO_CULL, com.mojang.blaze3d.buffers.BufferUsage.STATIC_WRITE')
            if 5 <= n <= 10:
                sub('0.003, 2.0F, builder', '0.003, builder')
                sub('context.draw(mesh', 'context.lineWidth(2.0F).draw(mesh')
        sub('GuiGraphicsExtractor','GuiGraphics')
        sub('extractRenderState(GuiGraphics','render(GuiGraphics')
        sub('method = "extractRenderState"','method = "method_25394"')
        sub('method = "blockEntityChanged"','method = "method_8524"')
        sub('method = "clicked"', 'method = "method_7593"')
        sub('@Accessor("container1")','@Accessor("field_5769")')
        sub('@Accessor("container2")','@Accessor("field_5771")')
        sub('ContainerInput','ClickType')
        sub('ItemStackTemplate','ItemStack')
        for x in ('template','inner'):
            sub(x+'.item().value()',x+'.getItem()')
            sub(x+'.count()',x+'.getCount()')
        sub('nonEmptyItemCopyStream().toList()', 'nonEmptyItems()')
        sub('serverboundPlay()', 'playC2S()')
        sub('clientboundPlay()', 'playS2C()')
        sub('getPos().x()', 'getPos().x')
        sub('getPos().z()', 'getPos().z')
        sub('ctx.outline(', 'ctx.submitOutline(' if n in (9,10) else 'ctx.renderOutline(')
        if n<=1: sub('BuiltInRegistries.ITEM.getValue(rl)', 'BuiltInRegistries.ITEM.get(rl)')
        if f.name=='Keybinds.java':
            sub('minecraft.player.sendSystemMessage(Component.literal("§e[备货板] §r" + text));','minecraft.gui.getChat().addMessage(Component.literal("§e[备货板] §r" + text));')
        if n<11:
            sub('Identifier','ResourceLocation')
            sub('.dimension().identifier()', '.dimension().location()')
            sub('import fi.dy.masa.malilib.render.GuiContext;', 'import net.minecraft.client.gui.GuiGraphics;' if 'import net.minecraft.client.gui.GuiGraphics;' not in s else '')
            sub('GuiContext.fromGuiGraphics(graphics)','graphics')
            sub('GuiContext', 'GuiGraphics')
        if n<9:
            sub('isOp(player.nameAndId())', 'isOp(player.getGameProfile())')
            sub('import net.minecraft.client.input.MouseButtonEvent;', '')
            sub('MouseButtonEvent event, boolean doubleClick','MouseButtonEvent event')
            sub('MouseButtonEvent event', 'double ex, double ey, int button')
            sub('super.mouseClicked(event, doubleClick)','super.mouseClicked(ex, ey, button)')
            sub('super.mouseDragged(event,','super.mouseDragged(ex, ey, button,')
            sub('super.mouseReleased(event)','super.mouseReleased(ex, ey, button)')
            if f.name=='StockpileScreen.java':
                sub('event.button()', 'button')
                sub('event.x()', 'ex')
                sub('event.y()', 'ey')
        if n<=5:
            sub('import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;','import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;')
            sub('import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;', 'import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;')
            sub('extends HudElement', 'extends HudRenderCallback')
            sub('HudElementRegistry.addLast(HUD_ID, new StockpileHud());','HudRenderCallback.EVENT.register(new StockpileHud());')
            sub('default void render(GuiGraphics','default void onHudRender(GuiGraphics')
            sub('RenderUtils.drawHoverText(ctx, mouseX, mouseY, lines);','RenderUtils.drawHoverText(mouseX, mouseY, lines, ctx);')
            sub('ctx.pose().pushMatrix()', 'ctx.pose().pushPose()')
            sub('ctx.pose().popMatrix()', 'ctx.pose().popPose()')
            sub('ctx.pose().scale(scale, scale)', 'ctx.pose().scale(scale, scale, 1.0F)')
        if n<=4:
            sub('getStringOr("id", "")', 'getString("id")')
            sub('getCompoundOrEmpty(', 'getCompound(')
            sub('getIntOr("count", 0)', 'getInt("count")')
            sub('stack.getIntOr("Count", 1)', '(stack.contains("Count") ? stack.getInt("Count") : 1)')
            s=re.sub(r'getListOrEmpty\((".*?")\)',r'getList(\1, 10)',s)
            sub('compound.keySet()', 'compound.getAllKeys()')
            sub('regionsTag.keySet()', 'regionsTag.getAllKeys()')
            sub('TagParser.parseCompoundFully(', 'TagParser.parseTag(')
            sub('public Path getDefaultDirectory()', 'public java.io.File getDefaultDirectory()')
            sub('buildTaskFromFile(entry.getDirectory(),', 'buildTaskFromFile(entry.getDirectory().toPath(),')
            sub('LitematicaSchematic.createFromFile(directory,','LitematicaSchematic.createFromFile(directory.toFile(),')
            sub('base = DataManager.getSchematicsBaseDirectory();','base = DataManager.getSchematicsBaseDirectory().toPath();')
            sub('placement.getSchematicFile()', '(placement.getSchematicFile() == null ? null : placement.getSchematicFile().toPath())')
        dst=d/'src'/f.name
        write(dst,s+'\n')
        result.append(dst)
    return result
tags={'261':'26.1','2611':'26.1.1','2612':'26.1.2','262':'26.2','263':'26.3','264':'26.4','2641':'26.4.1'}
vers=['1.21']+['1.21.'+str(i) for i in range(1,12)]

def folder(t):return root/tags.get(t,t)
def jbytes(data):return json.dumps(data,indent=2,ensure_ascii=False).encode()
def mod(tag):
    meta=json.loads((proj/'src/main/resources/fabric.mod.json').read_bytes())
    meta.update(json.loads((proj/'tools/targets.json').read_bytes())[tags.get(tag,tag)])
    return meta
def classes(d,tag,paths,ver):
    classesDir=Path(tempfile.mkdtemp(dir=d))
    files=sources('21' if ver==21 else ('261' if tag=='2611' else '264' if tag=='2641' else tag))
    if ver==21:files=adapt(d,files)
    compilejava(d,classesDir,paths,files,ver)
    with z.ZipFile(d/'local.jar','w',z.ZIP_DEFLATED) as jar:
        for base in (classesDir,proj/'src/main/resources'):
            for f in base.rglob('*'):
                if not f.is_file():continue
                rel=f.relative_to(base).as_posix()
                if rel=='fabric.mod.json':data=jbytes(mod(tag))
                else:data=f.read_bytes()
                if rel.endswith('.json'):json.loads(data)
                if ver==21 and rel.endswith('.mixins.json'):data=data.replace(b'JAVA_25',b'JAVA_21')
                jar.writestr(rel,data)
    print(tag,'compiled')

def compile_target(t):
    v=tags.get(t,t)
    d=folder(t)
    d.mkdir(parents=True,exist_ok=True)
    paths=read(proj/'deps'/v/'classpath.txt').split(os.pathsep)
    if t in tags:
        classes(d,t,paths,25)
    else:
        prepare(t)
        classes(d,t,[d/'mojang.jar',d/'moddeps.jar',*paths],21)
        lines=read(d/'names.tiny').splitlines()
        # Fabric lists only the declaring class for a virtual method. Omit inherited
        # overrides with no explicit entry so TinyRemapper can propagate the name.
        write(d/'runtime.tiny','\n'.join(l for l in lines if not l.startswith('\tm\t') or l.split('\t')[3]!=l.split('\t')[4])+'\n')
        call([*java,'-cp',cp([root,*tools]),'MapJar','local.jar','release.jar','runtime.tiny','named','intermediary','mojang.jar','moddeps.jar'],d,'release.log')

def package(group):
    is21=group=='1.21'
    entries={}
    mc=[]
    meta=mod('1.21' if is21 else '261')
    for k in ('entrypoints','mixins','suggests'):meta.pop(k)
    meta['depends']={'minecraft':mc,'java':'>=21' if is21 else '>=25','fabricloader':'>=0.18.0','material_stockpile_core':'*'}
    meta['jars']=[]
    for t in (vers if is21 else tags):
        v=tags.get(t,t)
        local=folder(t)/('release.jar' if is21 else 'local.jar')
        name=f'META-INF/jars/material-stockpile-{v}.jar'
        stream=io.BytesIO()
        with z.ZipFile(local) as jar,z.ZipFile(stream,'w',z.ZIP_DEFLATED) as out:
            for n in sorted(jar.namelist()):
                data=jar.read(n)
                if n=='fabric.mod.json':
                    inner=json.loads(data)
                    inner['id']='material_stockpile_core'
                    inner['version']='2.45.1-mc.'+v
                    inner['name']='投影备货板 · '+v
                    inner['depends']['minecraft']='='+v
                    data=jbytes(inner)
                out.writestr(z.ZipInfo(n),data,compress_type=z.ZIP_DEFLATED)
            assert 'fabric.mod.json' in out.NameToInfo
        mc.append('='+v)
        entries[name]=stream.getvalue()
        meta['jars'].append({'file':name})
    path=root/f'material_stockpile-2.45.1+mc{group}.x.jar'
    with z.ZipFile(path,'w') as out:
        out.writestr(z.ZipInfo('fabric.mod.json'),jbytes(meta))
        for n,b in entries.items():out.writestr(z.ZipInfo(n),b)
    print(path.name,mc)
    return path

if __name__=='__main__':
    root.mkdir(parents=True,exist_ok=True)
    groups=sys.argv[1:] or ['26','1.21']
    for group in groups:
        if group not in ('26','1.21'):raise ValueError(group)
        if group=='1.21':
            call([jdk/'javac.exe','-encoding','UTF-8','-cp',cp(tools),'-d',root,proj/'tools/JoinMappings.java',proj/'tools/MapJar.java'],root,'javacjoin.log')
        for t in (vers if group=='1.21' else tags):compile_target(t)
        package(group)
