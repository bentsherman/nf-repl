/*
 * Copyright 2026, Ben Sherman
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package nextflow.repl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import groovy.lang.GroovyClassLoader;
import nextflow.script.ast.ASTNodeMarker;
import nextflow.script.ast.FeatureFlagNode;
import nextflow.script.ast.ScriptNode;
import nextflow.script.ast.WorkflowNode;
import nextflow.script.control.CallArityVisitor;
import nextflow.script.control.GStringToStringVisitor;
import nextflow.script.control.LazyErrorCollector;
import nextflow.script.control.OpCriteriaVisitor;
import nextflow.script.control.PathCompareVisitor;
import nextflow.script.control.ScriptResolveVisitor;
import nextflow.script.control.ScriptToGroovyVisitor;
import nextflow.script.control.StripTypesVisitor;
import nextflow.script.control.TypeCheckingVisitor;
import nextflow.script.control.TypeError;
import nextflow.script.parser.ScriptLexer;
import nextflow.script.parser.ScriptParserPluginFactory;
import org.antlr.v4.runtime.CharStreams;
import nextflow.script.types.TypeCheckingUtils;
import org.codehaus.groovy.ast.ClassHelper;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.CodeVisitorSupport;
import org.codehaus.groovy.ast.expr.BinaryExpression;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.DeclarationExpression;
import org.codehaus.groovy.ast.expr.EmptyExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.TupleExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.ast.stmt.BlockStatement;
import org.codehaus.groovy.ast.stmt.ExpressionStatement;
import org.codehaus.groovy.ast.stmt.Statement;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilationUnit;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.Phases;
import org.codehaus.groovy.control.SourceUnit;
import org.codehaus.groovy.control.messages.SyntaxErrorMessage;
import org.codehaus.groovy.syntax.SyntaxException;
import org.codehaus.groovy.syntax.Token;
import org.codehaus.groovy.syntax.Types;

import static org.codehaus.groovy.ast.tools.GeneralUtils.constX;

/**
 * Compile a REPL snippet into a Groovy script class.
 *
 * Adapted from the Nextflow script compiler (nextflow.script.parser.v2.ScriptCompiler)
 * for a single source without includes. Snippets are compiled with static typing,
 * and variables from previous snippets are declared at the top of the snippet
 * while it is analyzed, then removed so that they are resolved at runtime
 * from the script binding.
 */
public class ReplCompiler {

    static final String MAIN_CLASS_NAME = "Main";

    private static final String BASE_CLASS_NAME = "nextflow.script.BaseScript";

    private static final List<ClassNode> DEFAULT_IMPORTS = List.of(
        ClassHelper.makeCached(java.nio.file.Path.class),
        ClassHelper.makeCached(nextflow.script.types.Value.class),
        ClassHelper.makeWithoutCaching("nextflow.util.Duration"),
        ClassHelper.makeWithoutCaching("nextflow.util.MemoryUnit"),
        ClassHelper.makeWithoutCaching("nextflow.util.VersionNumber")
    );

    private final CompilerConfiguration config;

    private final GroovyClassLoader loader;

    private final Map<String,ClassNode> variables;

    private CompilationUnit unit;

    private SourceUnit source;

    private List<TypeError> typeErrors = new ArrayList<>();

    private Map<String,ClassNode> assignedTypes = new LinkedHashMap<>();

    /**
     * @param parent
     * @param variables the variables of previous snippets and their types
     */
    public ReplCompiler(ClassLoader parent, Map<String,ClassNode> variables) {
        this.config = createConfig();
        this.loader = new GroovyClassLoader(parent, config);
        this.variables = variables;
    }

    private static CompilerConfiguration createConfig() {
        var config = new CompilerConfiguration();
        config.setScriptBaseClass(BASE_CLASS_NAME);
        config.setPluginFactory(new ScriptParserPluginFactory());
        return config;
    }

    public SourceUnit getSource() {
        return source;
    }

    public List<SyntaxErrorMessage> getErrors() {
        if( unit == null )
            return List.of();
        return errorsOf(unit);
    }

    /**
     * Get the type errors of the snippet, which do not fail the compilation.
     */
    public List<TypeError> getTypeErrors() {
        return typeErrors;
    }

    /**
     * Get the inferred type of each variable assigned by the snippet.
     */
    public Map<String,ClassNode> getAssignedTypes() {
        return assignedTypes;
    }

    /**
     * Compile a snippet into a script class.
     *
     * @param text
     */
    public Class compile(String text) throws CompilationFailedException {
        unit = new CompilationUnit(config, null, loader);
        unit.addPhaseOperation(su -> analyze(su), Phases.CONVERSION);
        source = unit.addSource(MAIN_CLASS_NAME, text);
        var collector = new SnippetClassLoader(loader).createCollector(unit, source);
        unit.setClassgenCallback(collector);
        unit.compile(Phases.CLASS_GENERATION);

        return (Class) collector.getLoadedClasses().stream()
            .filter(o -> o instanceof Class c && MAIN_CLASS_NAME.equals(c.getSimpleName()) && BASE_CLASS_NAME.equals(c.getSuperclass().getName()))
            .findFirst()
            .get();
    }

    /**
     * Determine whether a snippet is incomplete, i.e. it fails to
     * parse because it ends prematurely (e.g. an unclosed brace).
     *
     * @param text
     */
    public static boolean isIncomplete(String text) {
        if( text == null || text.isBlank() )
            return false;
        var unit = new CompilationUnit(createConfig());
        unit.addSource(MAIN_CLASS_NAME, text);
        try {
            unit.compile(Phases.CONVERSION);
            return false;
        }
        catch( CompilationFailedException e ) {
            return isIncomplete(errorsOf(unit), text);
        }
    }

    static boolean isIncomplete(List<SyntaxErrorMessage> errors, String text) {
        if( !errors.isEmpty() && hasUnclosedDelimiters(text) )
            return true;
        var lines = text.lines().toList();
        var lastLine = lines.size();
        var lastColumn = lines.isEmpty() ? 0 : lines.get(lines.size() - 1).length();
        for( var message : errors ) {
            var cause = message.getCause();
            if( cause.getMessage() != null && cause.getMessage().contains("<EOF>") )
                return true;
            if( cause.getStartLine() > lastLine || (cause.getStartLine() == lastLine && cause.getStartColumn() > lastColumn) )
                return true;
        }
        return false;
    }

    /**
     * Determine whether the text ends inside an unclosed bracket or string,
     * using the lexer mode stack.
     */
    static boolean hasUnclosedDelimiters(String text) {
        var lexer = new ScriptLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        try {
            while( lexer.nextToken().getType() != org.antlr.v4.runtime.Token.EOF ) {}
        }
        catch( RuntimeException | AssertionError e ) {
            // invalid input (e.g. unmatched closing bracket or unexpected character)
            return false;
        }
        return !lexer._modeStack.isEmpty();
    }

    private static List<SyntaxErrorMessage> errorsOf(CompilationUnit unit) {
        var errors = unit.getErrorCollector().getErrors();
        if( errors == null )
            return List.of();
        return errors.stream()
            .map(e -> e instanceof SyntaxErrorMessage sem ? sem : null)
            .filter(sem -> sem != null)
            .toList();
    }

    private void analyze(SourceUnit su) {
        var sn = (ScriptNode) su.getAST();
        if( !checkSnippet(su, sn) )
            return;

        // enable static typing
        sn.addFeatureFlag(new FeatureFlagNode("nextflow.enable.types", constX(true)));

        // declare the variables of previous snippets
        var entry = sn.getEntry();
        var block = (BlockStatement) entry.main;
        var declarations = declareVariables(block);

        // perform strict syntax checking
        var imports = new ArrayList<ClassNode>(DEFAULT_IMPORTS);
        imports.add(ClassHelper.makeCached(nextflow.script.types.Channel.class));
        new ScriptResolveVisitor(su, unit, imports, Collections.emptyList()).visit();
        if( su.getErrorCollector().hasErrors() )
            return;
        new CallArityVisitor(su).visit();
        if( su.getErrorCollector().hasErrors() )
            return;

        // type check the snippet (type errors do not fail the compilation)
        var errorCollector = new LazyErrorCollector(config);
        new TypeCheckingVisitor(su, errorCollector).visit();
        if( errorCollector.getErrors() != null ) {
            for( var message : errorCollector.getErrors() ) {
                if( message instanceof SyntaxErrorMessage sem && sem.getCause() instanceof TypeError te )
                    typeErrors.add(te);
            }
        }
        collectAssignedTypes(block);

        // remove the variable declarations so that previous variables are
        // resolved from the binding at runtime
        block.getStatements().removeAll(declarations);

        convertToGroovy(su, sn);
    }

    private static boolean checkSnippet(SourceUnit su, ScriptNode sn) {
        for( var node : sn.getDeclarations() ) {
            if( node instanceof WorkflowNode wn && wn.isEntry() && wn.isCodeSnippet() )
                continue;
            var cause = new SyntaxException("Script declarations are not supported in the REPL -- only statements are allowed", node);
            su.getErrorCollector().addErrorAndContinue(new SyntaxErrorMessage(cause, su));
            return false;
        }
        return sn.getEntry() != null && sn.getEntry().main instanceof BlockStatement;
    }

    /**
     * Declare the variables of previous snippets at the top of the snippet.
     *
     * A variable that is re-declared by the snippet is skipped, and a variable
     * that is re-assigned by the snippet is declared without a type, so that
     * it can be assigned to a value of a different type.
     *
     * @param block
     */
    private List<Statement> declareVariables(BlockStatement block) {
        var declared = new HashSet<String>();
        var assigned = new HashSet<String>();
        block.visit(new CodeVisitorSupport() {
            private int closureDepth = 0;

            @Override
            public void visitClosureExpression(ClosureExpression node) {
                closureDepth++;
                super.visitClosureExpression(node);
                closureDepth--;
            }

            @Override
            public void visitBinaryExpression(BinaryExpression node) {
                super.visitBinaryExpression(node);
                if( node instanceof DeclarationExpression de ) {
                    declared.addAll(targetNames(de.getLeftExpression()));
                }
                else if( node.getOperation().getType() == Types.ASSIGN && closureDepth == 0 ) {
                    assigned.addAll(targetNames(node.getLeftExpression()));
                }
            }
        });

        var result = new ArrayList<Statement>();
        for( var entry : variables.entrySet() ) {
            var name = entry.getKey();
            if( declared.contains(name) )
                continue;
            var variable = new VariableExpression(name);
            if( entry.getValue() != null && !assigned.contains(name) )
                variable.putNodeMetaData(ASTNodeMarker.INFERRED_TYPE, entry.getValue());
            var assign = Token.newSymbol(Types.ASSIGN, -1, -1);
            result.add(new ExpressionStatement(new DeclarationExpression(variable, assign, EmptyExpression.INSTANCE)));
        }
        block.getStatements().addAll(0, result);
        return result;
    }

    private static List<String> targetNames(Expression target) {
        var targets = target instanceof TupleExpression te ? te.getExpressions() : List.of(target);
        var result = new ArrayList<String>();
        for( var el : targets ) {
            if( el instanceof VariableExpression ve )
                result.add(ve.getName());
        }
        return result;
    }

    /**
     * Collect the inferred type of each variable that is assigned
     * at the top level of the snippet.
     *
     * @param block
     */
    private void collectAssignedTypes(BlockStatement block) {
        block.visit(new CodeVisitorSupport() {
            @Override
            public void visitClosureExpression(ClosureExpression node) {
                // variables cannot be implicitly declared in a closure
            }

            @Override
            public void visitBinaryExpression(BinaryExpression node) {
                super.visitBinaryExpression(node);
                if( node instanceof DeclarationExpression || node.getOperation().getType() != Types.ASSIGN )
                    return;
                var target = node.getLeftExpression();
                var targets = target instanceof TupleExpression te ? te.getExpressions() : List.of(target);
                for( var el : targets ) {
                    if( el instanceof VariableExpression ve )
                        assignedTypes.put(ve.getName(), TypeCheckingUtils.getType((Expression) ve));
                }
            }
        });
    }

    private void convertToGroovy(SourceUnit su, ScriptNode sn) {
        for( var type : DEFAULT_IMPORTS )
            sn.addImport(type.getNameWithoutPackage(), type);
        sn.addStaticStarImport(null, ClassHelper.makeWithoutCaching("nextflow.Nextflow"));
        sn.addImport("channel", ClassHelper.makeWithoutCaching(ReplChannelNamespace.class.getName()));

        var cn = sn.getClasses().get(0);
        new ScriptToGroovyVisitor(su).visit();
        new StripTypesVisitor(su).visitClass(cn);
        new PathCompareVisitor(su).visitClass(cn);
        new OpCriteriaVisitor(su).visitClass(cn);
        new GStringToStringVisitor(su).visitClass(cn);
    }

    private static class SnippetClassLoader extends GroovyClassLoader {
        SnippetClassLoader(GroovyClassLoader parent) {
            super(parent);
        }

        @Override
        protected ClassCollector createCollector(CompilationUnit unit, SourceUnit su) {
            return super.createCollector(unit, su);
        }
    }

}
