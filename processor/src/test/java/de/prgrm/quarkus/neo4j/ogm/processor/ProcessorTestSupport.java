package de.prgrm.quarkus.neo4j.ogm.processor;

import static com.google.common.truth.Truth.assertThat;
import static com.google.testing.compile.CompilationSubject.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;

import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;

import com.google.testing.compile.Compilation;
import com.google.testing.compile.Compiler;
import com.google.testing.compile.JavaFileObjects;

/**
 * Runs the {@link EntityMapperProcessor} on small sources in package {@code test}.
 */
abstract class ProcessorTestSupport {

    static final String IMPORTS = """
            package test;

            import java.util.*;
            import java.time.*;
            import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.*;
            import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.GenerateRepository.RepositoryType;
            import de.prgrm.quarkus.neo4j.ogm.runtime.enums.*;
            import de.prgrm.quarkus.neo4j.ogm.runtime.config.FieldMappingStrategy;
            import de.prgrm.quarkus.neo4j.ogm.runtime.converter.AttributeConverter;

            """;

    /** A source file {@code test.<name>} with the common imports prepended. */
    static JavaFileObject source(String name, String body) {
        return JavaFileObjects.forSourceString("test." + name, IMPORTS + body);
    }

    static Compilation compile(JavaFileObject... sources) {
        return Compiler.javac()
                .withProcessors(new EntityMapperProcessor())
                .withOptions("-Xlint:-processing")
                .compile(sources);
    }

    /** Asserts that compilation succeeded without any warning from the processor. */
    static void assertCompilesCleanly(Compilation compilation) {
        assertThat(compilation).succeeded();
        assertThat(compilation.diagnostics().stream()
                .filter(d -> d.getKind() == Diagnostic.Kind.WARNING || d.getKind() == Diagnostic.Kind.MANDATORY_WARNING)
                .map(d -> d.getMessage(null))
                .toList()).isEmpty();
    }

    static String generated(Compilation compilation, String className) {
        try {
            return compilation.generatedSourceFile("test." + className).orElseThrow(
                    () -> new AssertionError("not generated: " + className)).getCharContent(true).toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Getter/setter pair for a field. */
    static String accessors(String type, String name) {
        String cap = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        return "public " + type + " get" + cap + "() { return " + name + "; }\n"
                + "public void set" + cap + "(" + type + " v) { this." + name + " = v; }\n";
    }
}
