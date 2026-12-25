package com.tencent.qqnt.patcher;

import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.tree.CommonTree;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.jf.baksmali.Adaptors.ClassDefinition;
import org.jf.baksmali.BaksmaliOptions;
import org.jf.baksmali.formatter.BaksmaliWriter;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.writer.builder.DexBuilder;
import org.jf.dexlib2.writer.io.FileDataStore;
import org.jf.dexlib2.writer.io.MemoryDataStore;
import org.jf.dexlib2.writer.pool.DexPool;
import org.jf.smali.smaliFlexLexer;
import org.jf.smali.smaliParser;
import org.jf.smali.smaliTreeWalker;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DexPatcher {

    public static void main(String[] args) {
        if (args.length < 1) {
            System.err.println("用法: java DexPatcher <batch_config.txt>");
            System.exit(1);
        }

        String batchConfigFile = args[0];
        try {
            long t0 = System.currentTimeMillis();
            List<DexTask> tasks = loadBatchTasks(batchConfigFile);
            Opcodes opcodes = Opcodes.forApi(26);

            int totalTasks = tasks.size();
            int availableCores = Runtime.getRuntime().availableProcessors();
            int threadCount = Math.max(1, Math.min(totalTasks, availableCores));

            System.out.println("[DexPatcher:START] TOTAL=" + totalTasks + ",THREADS=" + threadCount);
            System.out.flush();

            ExecutorService executor = Executors.newFixedThreadPool(threadCount);
            List<Future<?>> futures = new ArrayList<>();

            for (DexTask task : tasks) {
                futures.add(executor.submit(() -> {
                    String dexName = new File(task.dexIn).getName();
                    try {
                        long tTask = System.currentTimeMillis();
                        patchSingleDex(task, opcodes);
                        long cost = System.currentTimeMillis() - tTask;

                        // 将警告写入专属 .warn 文件
                        writeWarningsToFile(task);

                        System.out.println("[DexPatcher:TASK_DONE] NAME=" + dexName + ",COST=" + cost + ",WARNS=" + task.warnings.size());
                        System.out.flush();
                    } catch (Throwable e) {
                        System.err.println("[DexPatcher:TASK_FAIL] NAME=" + dexName + ",MSG=" + e.getMessage());
                        e.printStackTrace(System.err);
                        new File(task.dexOut).delete();
                        if (task.dexWarn != null) new File(task.dexWarn).delete();
                        throw new RuntimeException("Patch failed for " + task.dexIn, e);
                    }
                }));
            }

            boolean hasError = false;
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Exception e) {
                    hasError = true;
                }
            }
            executor.shutdown();

            if (hasError) {
                System.err.println("[DexPatcher:ERROR] 存在构建失败的分包，终止流程");
                System.exit(1);
            }

            System.out.println("[DexPatcher:ALL_DONE] COST=" + (System.currentTimeMillis() - t0));
            System.out.flush();
        } catch (Throwable t) {
            System.err.println("[DexPatcher:FATAL] 引擎主流程捕获异常: " + t.getMessage());
            System.exit(1);
        }
    }

    private static void writeWarningsToFile(DexTask task) {
        if (task.dexWarn == null || task.dexWarn.trim().isEmpty()) return;
        File wFile = new File(task.dexWarn);
        if (task.warnings.isEmpty()) {
            if (wFile.exists()) wFile.delete();
            return;
        }

        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(wFile), StandardCharsets.UTF_8))) {
            for (String w : task.warnings) {
                bw.write(w);
                bw.newLine();
            }
            bw.flush();
        } catch (Throwable ignored) {}
    }

    private static void patchSingleDex(DexTask task, Opcodes opcodes) throws Exception {
        if (task.rules.isEmpty()) {
            copyFile(new File(task.dexIn), new File(task.dexOut));
            return;
        }

        DexBackedDexFile dexFile;
        try (InputStream is = new BufferedInputStream(new FileInputStream(task.dexIn))) {
            dexFile = DexBackedDexFile.fromInputStream(opcodes, is);
        }

        Map<String, List<PatchRule>> ruleMap = new HashMap<>();
        for (PatchRule r : task.rules) {
            ruleMap.computeIfAbsent(r.targetClass, k -> new ArrayList<>()).add(r);
        }

        BaksmaliOptions baksmaliOptions = new BaksmaliOptions();
        baksmaliOptions.localsDirective = true; // 统一强制使用 .locals 规范输出，实现形参与局部变量在语法层面的彻底隔离
        Map<String, ClassDef> replacedClasses = new HashMap<>();

        for (ClassDef classDef : dexFile.getClasses()) {
            String clsType = classDef.getType();
            List<PatchRule> matchedRules = ruleMap.get(clsType);

            if (matchedRules != null && !matchedRules.isEmpty()) {
                try {
                    String smaliCode = disassembleClass(classDef, baksmaliOptions);
                    smaliCode = smaliCode.replace("\r\n", "\n");
                    for (PatchRule r : matchedRules) {
                        smaliCode = applyRule(smaliCode, r, task);
                    }

                    ClassDef newClassDef = assembleSingleClassInMemory(smaliCode, opcodes, clsType, task);
                    if (newClassDef != null) {
                        replacedClasses.put(clsType, newClassDef);
                    } else {
                        task.warnings.add("类汇编未产生结果，保留原类: " + clsType);
                    }
                } catch (Throwable t) {
                    task.warnings.add("修补类 " + clsType + " 异常，保留原类: " + t.getMessage());
                }
            }
        }

        DexPool dexPool = new DexPool(opcodes);
        for (ClassDef classDef : dexFile.getClasses()) {
            if (replacedClasses.containsKey(classDef.getType())) {
                dexPool.internClass(replacedClasses.get(classDef.getType()));
            } else {
                dexPool.internClass(classDef);
            }
        }

        File outFile = new File(task.dexOut);
        if (outFile.exists()) outFile.delete();
        dexPool.writeTo(new FileDataStore(outFile));
    }

    private static String disassembleClass(ClassDef classDef, BaksmaliOptions options) throws Exception {
        StringWriter sw = new StringWriter();
        BaksmaliWriter bw = new BaksmaliWriter(sw, null);
        ClassDefinition cd = new ClassDefinition(options, classDef);
        cd.writeTo(bw);
        bw.close();
        return sw.toString();
    }

    private static ClassDef assembleSingleClassInMemory(String smaliCode, Opcodes opcodes, String classType, DexTask task) {
        try {
            StringReader reader = new StringReader(smaliCode);
            smaliFlexLexer lexer = new smaliFlexLexer(reader, opcodes.api);

            String virtualFileName = (classType != null) ? classType.replaceAll("[L;]", "").replace('/', '.') + ".smali" : "inline.smali";
            lexer.setSourceFile(new File(virtualFileName));

            CommonTokenStream tokens = new CommonTokenStream(lexer);
            smaliParser parser = new smaliParser(tokens);
            parser.setApiLevel(opcodes.api);
            parser.setVerboseErrors(false);

            smaliParser.smali_file_return result = parser.smali_file();
            if (parser.getNumberOfSyntaxErrors() > 0 || lexer.getNumberOfSyntaxErrors() > 0) {
                task.warnings.add("Smali 语法解析错误 [" + classType + "]: 发现 " + parser.getNumberOfSyntaxErrors() + " 处语法错误");
                return null;
            }

            CommonTree tree = (CommonTree) result.getTree();
            CommonTreeNodeStream treeStream = new CommonTreeNodeStream(tree);
            treeStream.setTokenStream(tokens);

            DexBuilder dexBuilder = new DexBuilder(opcodes);
            smaliTreeWalker dexGen = new smaliTreeWalker(treeStream);
            dexGen.setDexBuilder(dexBuilder);
            dexGen.setApiLevel(opcodes.api);
            dexGen.setVerboseErrors(false);
            dexGen.smali_file();

            if (dexGen.getNumberOfSyntaxErrors() > 0) {
                task.warnings.add("Smali 语义生成错误 [" + classType + "]");
                return null;
            }

            MemoryDataStore memoryStore = new MemoryDataStore();
            dexBuilder.writeTo(memoryStore);

            DexBackedDexFile singleDex = new DexBackedDexFile(opcodes, memoryStore.getData());
            Set<? extends ClassDef> classes = singleDex.getClasses();
            return classes.isEmpty() ? null : classes.iterator().next();

        } catch (Throwable t) {
            task.warnings.add("内存汇编类失败 [" + classType + "]: " + t.getMessage());
            return null;
        }
    }

    private static int calculateMaxRegisterIndex(String smaliSnippet) {
        int maxIndex = -1;
        Matcher m = Pattern.compile("(?<![\\w$])v(\\d+)(?![\\w$])").matcher(smaliSnippet);
        while (m.find()) {
            try {
                int idx = Integer.parseInt(m.group(1));
                if (idx > maxIndex) maxIndex = idx;
            } catch (Throwable ignored) {}
        }
        return maxIndex;
    }

    /**
     * 准确解析 Dalvik 方法签名的形参寄存器占用数 (包含 this 及 long/double 占双寄存器)
     */
    private static int countMethodParameterRegisters(String methodHeader) {
        int paramRegs = 0;
        int start = methodHeader.indexOf('(');
        int end = methodHeader.indexOf(')');
        if (start < 0 || end <= start) {
            return 0;
        }

        String prefix = methodHeader.substring(0, start);
        boolean isStatic = prefix.matches("(?s).*\\bstatic\\b.*");
        if (!isStatic) {
            paramRegs = 1; // p0 为 this 实例
        }

        String params = methodHeader.substring(start + 1, end);
        int i = 0;
        int len = params.length();
        while (i < len) {
            char c = params.charAt(i);
            if (c == '[') {
                while (i < len && params.charAt(i) == '[') i++;
                if (i < len && params.charAt(i) == 'L') {
                    while (i < len && params.charAt(i) != ';') i++;
                }
                paramRegs += 1;
            } else if (c == 'L') {
                while (i < len && params.charAt(i) != ';') i++;
                paramRegs += 1;
            } else if (c == 'J' || c == 'D') {
                paramRegs += 2; // long 与 double 占用 2 个寄存器
            } else {
                paramRegs += 1; // 基本类型占用 1 个寄存器
            }
            i++;
        }
        return paramRegs;
    }

    /**
     * 安全展开 REGEX_REPLACE 模板中的 \0..\N 捕获组，保留其余字面量 $ 与 \（兼容历史 \$ 写法）
     */
    private static String expandRegexReplacement(String template, Matcher rm) {
        StringBuilder out = new StringBuilder(template.length() + 32);
        int len = template.length();
        int groupCount = rm.groupCount();
        int i = 0;
        while (i < len) {
            char c = template.charAt(i);
            if (c == '\\' && i + 1 < len) {
                char next = template.charAt(i + 1);
                if (next >= '0' && next <= '9') {
                    int j = i + 1;
                    int idx = 0;
                    int bestIdx = -1;
                    int bestEnd = j;
                    while (j < len) {
                        char d = template.charAt(j);
                        if (d < '0' || d > '9') break;
                        idx = idx * 10 + (d - '0');
                        j++;
                        if (idx <= groupCount) {
                            bestIdx = idx;
                            bestEnd = j;
                        } else {
                            break;
                        }
                    }
                    if (bestIdx >= 0) {
                        String g = rm.group(bestIdx);
                        if (g != null) out.append(g);
                        i = bestEnd;
                        continue;
                    }
                } else if (next == '$') {
                    out.append('$');
                    i += 2;
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static String applyRule(String code, PatchRule rule, DexTask task) {
        if ("SUPER_REPLACE".equals(rule.type)) {
            String oldSuper = rule.regex;
            String newSuper = (rule.smali == null) ? "" : rule.smali.trim();
            if (oldSuper == null || oldSuper.isEmpty() || newSuper.isEmpty()) {
                task.warnings.add("SUPER_REPLACE 规则缺少 REGEX 或 SMALI [" + rule.targetClass + "]");
                return code;
            }
            String oldLine = ".super " + oldSuper;
            String newLine = ".super " + newSuper;
            if (!code.contains(oldLine)) {
                if (!code.contains(newLine)) {
                    task.warnings.add("SUPER_REPLACE 未找到目标 super: " + oldLine + " [" + rule.targetClass + "]");
                }
                return code;
            }
            return code.replace(oldLine, newLine);
        }

        String methodName = rule.targetMethod;
        if (methodName == null) methodName = "";

        Pattern pattern;
        if (methodName.contains("(")) {
            String escaped = Pattern.quote(methodName);
            pattern = Pattern.compile("(\\.method[^\\n]*\\s+" + escaped + "\\s*?\\n.*?\\.end method)", Pattern.DOTALL);
        } else if ("<init>".equals(methodName)) {
            pattern = Pattern.compile("(\\.method[^\\n]*\\s+<init>\\([^\\n]*\\)\\w*?\\s*?\\n.*?\\.end method)", Pattern.DOTALL);
        } else {
            String escaped = Pattern.quote(methodName);
            pattern = Pattern.compile("(\\.method[^\\n]*\\s+" + escaped + "\\b.*?\\.end method)", Pattern.DOTALL);
        }

        Matcher methodMatcher = pattern.matcher(code);
        if (!methodMatcher.find()) {
            if ("<clinit>()V".equals(rule.targetMethod) && "INSERT_BEFORE".equals(rule.type)) {
                int req = Math.max(0, calculateMaxRegisterIndex(rule.smali) + 1);
                StringBuilder sb = new StringBuilder();
                sb.append("\n# injected by DexPatcher\n");
                sb.append(".method static constructor <clinit>()V\n");
                sb.append("    .locals ").append(req).append("\n\n");
                sb.append("    ").append(rule.smali.trim()).append("\n\n");
                sb.append("    return-void\n");
                sb.append(".end method\n");
                int idx = code.indexOf("\n.method ");
                if (idx < 0) idx = code.length();
                return code.substring(0, idx) + sb.toString() + code.substring(idx);
            }
            task.warnings.add("未在类中定位到目标方法: " + rule.targetClass + "->" + rule.targetMethod);
            return code;
        }

        methodMatcher.reset();

        if ("REPLACE".equals(rule.type)) {
            String normNew = rule.smali == null ? "" : rule.smali.replaceAll("\\s+", "");
            StringBuffer sb = new StringBuffer();
            while (methodMatcher.find()) {
                String mBody = methodMatcher.group(1);
                if (!normNew.isEmpty() && mBody.replaceAll("\\s+", "").equals(normNew)) {
                    methodMatcher.appendReplacement(sb, Matcher.quoteReplacement(mBody));
                } else {
                    methodMatcher.appendReplacement(sb, Matcher.quoteReplacement(rule.smali));
                }
            }
            methodMatcher.appendTail(sb);
            return sb.toString();
        } else if ("INSERT_BEFORE".equals(rule.type)) {
            int requiredLocals = calculateMaxRegisterIndex(rule.smali) + 1;
            StringBuffer sb = new StringBuffer();
            while (methodMatcher.find()) {
                String mBody = methodMatcher.group(1);

                // 1. 优先匹配标准的 .locals 指令并执行安全扩容 (只增不减)
                Matcher localsMatcher = Pattern.compile("(\\.locals\\s+)(\\d+)").matcher(mBody);
                if (localsMatcher.find()) {
                    int curLocals = Integer.parseInt(localsMatcher.group(2));
                    if (curLocals < requiredLocals) {
                        mBody = localsMatcher.replaceFirst("$1" + requiredLocals);
                    }
                } else {
                    // 2. 兜底保护：若遇到 .registers N，精准保留原方法所有局部变量，再按需追加插桩空间
                    Matcher regMatcher = Pattern.compile("(\\.registers\\s+)(\\d+)").matcher(mBody);
                    if (regMatcher.find()) {
                        int curRegs = Integer.parseInt(regMatcher.group(2));
                        int paramRegs = countMethodParameterRegisters(mBody);
                        int origLocals = Math.max(0, curRegs - paramRegs);
                        int newLocals = Math.max(origLocals, requiredLocals);
                        mBody = regMatcher.replaceFirst(".locals " + newLocals);
                    }
                }

                Matcher headerMatcher = Pattern.compile("(\\.registers\\s+\\d+|\\.locals\\s+\\d+)").matcher(mBody);
                if (headerMatcher.find()) {
                    int idx = headerMatcher.end();
                    String newBody = mBody.substring(0, idx) + "\n" + rule.smali + "\n" + mBody.substring(idx);
                    methodMatcher.appendReplacement(sb, Matcher.quoteReplacement(newBody));
                } else {
                    methodMatcher.appendReplacement(sb, Matcher.quoteReplacement(mBody));
                }
            }
            methodMatcher.appendTail(sb);
            return sb.toString();
        } else if ("REGEX_REPLACE".equals(rule.type)) {
            String tpl = (rule.smali == null) ? "" : rule.smali;
            Pattern rp = Pattern.compile(rule.regex);
            StringBuffer sb = new StringBuffer();
            while (methodMatcher.find()) {
                String mBody = methodMatcher.group(1);
                Matcher rm = rp.matcher(mBody);
                StringBuffer replacedSb = new StringBuffer();
                int hitCount = 0;
                while (rm.find()) {
                    hitCount++;
                    String expanded = expandRegexReplacement(tpl, rm);
                    rm.appendReplacement(replacedSb, Matcher.quoteReplacement(expanded));
                }
                rm.appendTail(replacedSb);

                if (hitCount == 0) {
                    task.warnings.add("规则 [" + rule.targetMethod.split("\\(")[0] + "] 正则命中 0 处: " + rule.regex);
                }

                methodMatcher.appendReplacement(sb, Matcher.quoteReplacement(replacedSb.toString()));
            }
            methodMatcher.appendTail(sb);
            return sb.toString();
        }
        return code;
    }

    private static List<DexTask> loadBatchTasks(String configFile) throws Exception {
        List<DexTask> taskList = new ArrayList<>();
        File file = new File(configFile);
        if (!file.exists()) return taskList;

        String raw = new String(readFile(file), StandardCharsets.UTF_8);
        String[] dexBlocks = raw.split("===DEX_TASK_SPLIT===");

        for (String dBlock : dexBlocks) {
            if (dBlock.trim().isEmpty()) continue;
            DexTask task = new DexTask();
            String[] ruleBlocks = dBlock.trim().split("===RULE_SPLIT===");

            for (int i = 0; i < ruleBlocks.length; i++) {
                String rBlock = ruleBlocks[i].trim();
                if (rBlock.isEmpty()) continue;

                if (i == 0) {
                    String[] lines = rBlock.split("\n");
                    for (String l : lines) {
                        if (l.startsWith("DEX_IN=")) task.dexIn = l.substring(7).trim();
                        else if (l.startsWith("DEX_OUT=")) task.dexOut = l.substring(8).trim();
                        else if (l.startsWith("DEX_WARN=")) task.dexWarn = l.substring(9).trim();
                    }
                } else {
                    PatchRule r = new PatchRule();
                    String[] lines = rBlock.split("\n");
                    StringBuilder smaliSb = new StringBuilder();
                    boolean readingSmali = false;

                    for (String l : lines) {
                        if (!readingSmali) {
                            if (l.startsWith("TARGET_CLASS=")) r.targetClass = l.substring(13).trim();
                            else if (l.startsWith("TARGET_METHOD=")) r.targetMethod = l.substring(14).trim();
                            else if (l.startsWith("TYPE=")) r.type = l.substring(5).trim();
                            else if (l.startsWith("REGEX=")) r.regex = l.substring(6).trim();
                            else if (l.trim().equals("---SMALI_START---")) readingSmali = true;
                        } else {
                            if (l.trim().equals("---SMALI_END---")) {
                                readingSmali = false;
                            } else {
                                smaliSb.append(l).append("\n");
                            }
                        }
                    }
                    r.smali = smaliSb.toString().trim();
                    if (r.targetClass != null && r.targetMethod != null) {
                        task.rules.add(r);
                    }
                }
            }
            if (task.dexIn != null && task.dexOut != null) {
                taskList.add(task);
            }
        }
        return taskList;
    }

    private static byte[] readFile(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        }
    }

    static class DexTask {
        String dexIn;
        String dexOut;
        String dexWarn;
        List<PatchRule> rules = new ArrayList<>();
        List<String> warnings = Collections.synchronizedList(new ArrayList<>());
    }

    static class PatchRule {
        String targetClass;
        String targetMethod;
        String type;
        String regex;
        String smali;
    }
}