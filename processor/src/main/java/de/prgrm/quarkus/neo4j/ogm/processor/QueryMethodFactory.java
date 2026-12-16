package de.prgrm.quarkus.neo4j.ogm.processor;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.*;
import javax.lang.model.type.MirroredTypeException;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Types;

import com.palantir.javapoet.*;

import de.prgrm.quarkus.neo4j.ogm.processor.types.EnumTypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.types.ValueCodec;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.EnumType;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.ReturnType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Queries;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Query;

final class QueryMethodFactory {

    /**
     * Builds the parameter map of generated methods; unlike {@code Map.of} it allows {@code null} values and
     * any number of parameters.
     */
    private static final ClassName QUERY_PARAMETERS = ClassName.get(
            "de.prgrm.quarkus.neo4j.ogm.runtime.repository.util", "QueryParameters");

    private static final Pattern PARAM_PATTERN = Pattern.compile("\\$([A-Za-z_][A-Za-z0-9_]*)");

    private QueryMethodFactory() {
    }

    static List<MethodSpec> buildQueryMethods(TypeElement entityType, boolean reactive, ProcessingEnvironment env) {
        List<MethodSpec> methods = new ArrayList<>();

        Queries queriesAnnotation = entityType.getAnnotation(Queries.class);
        if (queriesAnnotation == null) {
            return methods;
        }

        for (Query q : queriesAnnotation.value()) {
            methods.add(buildMethodForQuery(entityType, q, reactive, env));
        }

        return methods;
    }

    /**
     * Names used in a generated method: the Java parameter name of every Cypher parameter (Cypher names
     * that are Java keywords or otherwise not usable get a trailing underscore), and internal names for
     * the query local and lambda parameters that collide with none of them.
     */
    private record Names(Map<String, String> javaNames, String cypher, String record) {

        static Names of(List<String> cypherParams) {
            Map<String, String> javaNames = new LinkedHashMap<>();
            Set<String> used = new HashSet<>();
            for (String p : cypherParams) {
                // Names starting with "__" are reserved for generated locals and lambda parameters.
                String candidate = p.startsWith("__") ? "p" + p : p;
                while (!SourceVersion.isName(candidate) || used.contains(candidate)) {
                    candidate = candidate + "_";
                }
                used.add(candidate);
                javaNames.put(p, candidate);
            }
            return new Names(javaNames, unique("__cypher", used), unique("__record", used));
        }

        private static String unique(String base, Set<String> used) {
            String name = base;
            for (int i = 1; used.contains(name); i++) {
                name = base + i;
            }
            used.add(name);
            return name;
        }

        String java(String cypherName) {
            return javaNames.get(cypherName);
        }
    }

    private static MethodSpec buildMethodForQuery(
            TypeElement entityType,
            Query q,
            boolean reactive,
            ProcessingEnvironment env) {

        String methodName = q.name();
        String cypherQuery = q.cypher()
                .stripIndent()
                .trim();

        ReturnType returnType = q.returnType();

        boolean transactional = q.transactional();

        List<String> paramNames = extractParamNames(cypherQuery);
        Names names = Names.of(paramNames);

        Map<String, TypeName> explicitTypes = new LinkedHashMap<>();
        for (Query.Param param : q.paramTypes()) {
            explicitTypes.put(param.name(), getTypeFromAnnotation(param));
        }

        boolean hasRet = hasReturn(cypherQuery);
        boolean hasWrite = hasWriteClause(cypherQuery);

        MethodSpec.Builder mb = MethodSpec.methodBuilder(methodName)
                .addModifiers(Modifier.PUBLIC)
                // $S emits a properly escaped Java string literal, so a Cypher query containing
                // quotes or backslashes cannot corrupt or inject into the generated source.
                .addStatement("String $L = $S", names.cypher(), cypherQuery);

        for (String p : paramNames) {
            TypeName resolved = explicitTypes.getOrDefault(p, resolveParamType(entityType, p, env));
            mb.addParameter(resolved, names.java(p));
        }

        CodeBlock params = paramNames.isEmpty()
                ? CodeBlock.of("$T.of()", Map.class)
                : CodeBlock.of("$T.of($L)", QUERY_PARAMETERS, buildMapArgs(paramNames, names, explicitTypes, entityType, env));

        // --- Projection support: check for resultClass ---
        TypeMirror resultClassMirror = getResultClassMirror(q);
        boolean isProjection = resultClassMirror != null
                && resultClassMirror.getKind() != TypeKind.VOID;

        if (isProjection) {
            return buildProjectionMethod(reactive, mb, returnType, resultClassMirror,
                    hasWrite, transactional, names, params, env);
        }

        // VOID: run the statement (in a write transaction) and discard the result, whatever it returns.
        if (returnType == ReturnType.VOID) {
            return buildWriteOnlyMethod(reactive, mb, names, params);
        }

        if (returnType == ReturnType.BOOLEAN
                || returnType == ReturnType.LONG
                || returnType == ReturnType.STRING
                || returnType == ReturnType.SCALAR) {
            // A writing query needs a write transaction, also when it returns a scalar.
            String repoCall = (transactional || hasWrite) ? "executeScalar" : "queryScalar";
            return buildScalarMethod(reactive, mb, repoCall, returnType, names, params);
        }

        String repoCall;
        if (!transactional) {
            if (hasWrite && !hasRet) {
                return buildWriteOnlyMethod(reactive, mb, names, params);
            } else if (hasWrite) {
                repoCall = (returnType == ReturnType.LIST) ? "executeQuery" : "executeReturning";
            } else {
                repoCall = (returnType == ReturnType.LIST) ? "query" : "querySingle";
            }
        } else {
            repoCall = (returnType == ReturnType.LIST) ? "executeQuery" : "executeReturning";
        }

        if (returnType == ReturnType.LIST) {
            if (reactive) {
                mb.returns(ParameterizedTypeName.get(
                        ClassName.get("io.smallrye.mutiny", "Uni"),
                        ParameterizedTypeName.get(ClassName.get(List.class), TypeName.get(entityType.asType()))));
            } else {
                mb.returns(ParameterizedTypeName.get(ClassName.get(List.class), TypeName.get(entityType.asType())));
            }
        } else {
            if (reactive) {
                mb.returns(ParameterizedTypeName.get(
                        ClassName.get("io.smallrye.mutiny", "Uni"),
                        TypeName.get(entityType.asType())));
            } else {
                mb.returns(TypeName.get(entityType.asType()));
            }
        }

        // The reactive repository streams lists as Multi; the method returns Uni<List<T>>.
        String suffix = (reactive && returnType == ReturnType.LIST) ? ".collect().asList()" : "";
        mb.addStatement("return $L($L, $L)" + suffix, repoCall, names.cypher(), params);

        return mb.build();
    }

    // ========================= Projection Methods =========================

    private static MethodSpec buildProjectionMethod(
            boolean reactive,
            MethodSpec.Builder mb,
            ReturnType returnType,
            TypeMirror resultClassMirror,
            boolean hasWrite,
            boolean transactional,
            Names names,
            CodeBlock params,
            ProcessingEnvironment env) {

        TypeElement resultType = (TypeElement) env.getTypeUtils().asElement(resultClassMirror);
        ClassName resultClassName = ClassName.get(resultType);

        // Determine which repository method to call
        String repoCall;
        boolean isList = (returnType == ReturnType.LIST);
        if (transactional || hasWrite) {
            repoCall = isList ? "executeScalarList" : "executeScalar";
        } else {
            repoCall = isList ? "queryScalarList" : "queryScalar";
        }

        // Set return type
        if (isList) {
            TypeName listType = ParameterizedTypeName.get(ClassName.get(List.class), resultClassName);
            if (reactive) {
                mb.returns(ParameterizedTypeName.get(ClassName.get("io.smallrye.mutiny", "Uni"), listType));
            } else {
                mb.returns(listType);
            }
        } else {
            if (reactive) {
                mb.returns(ParameterizedTypeName.get(ClassName.get("io.smallrye.mutiny", "Uni"), resultClassName));
            } else {
                mb.returns(resultClassName);
            }
        }

        // Build the mapping lambda
        CodeBlock mapperLambda;
        if (resultType.getKind() == ElementKind.RECORD) {
            mapperLambda = buildRecordMapperLambda(resultType, resultClassName, names.record(), env);
        } else {
            mapperLambda = buildDtoMapperLambda(resultType, resultClassName, names.record(), env);
        }

        mb.addStatement("return $L($L, $L, $L)", repoCall, names.cypher(), params, mapperLambda);
        return mb.build();
    }

    private static CodeBlock buildRecordMapperLambda(
            TypeElement recordType,
            ClassName resultClassName,
            String r,
            ProcessingEnvironment env) {

        List<? extends RecordComponentElement> components = recordType.getRecordComponents();

        CodeBlock.Builder lambda = CodeBlock.builder();
        lambda.add("$L -> new $T(", r, resultClassName);

        for (int i = 0; i < components.size(); i++) {
            if (i > 0) {
                lambda.add(", ");
            }
            RecordComponentElement comp = components.get(i);
            String name = comp.getSimpleName().toString();
            TypeMirror type = comp.asType();
            lambda.add(generateValueExtraction(r, name, type, env));
        }

        lambda.add(")");
        return lambda.build();
    }

    private static CodeBlock buildDtoMapperLambda(
            TypeElement dtoType,
            ClassName resultClassName,
            String r,
            ProcessingEnvironment env) {

        List<VariableElement> fields = ElementFilter.fieldsIn(dtoType.getEnclosedElements())
                .stream()
                .filter(f -> !f.getModifiers().contains(Modifier.STATIC))
                .toList();

        CodeBlock.Builder lambda = CodeBlock.builder();
        lambda.add("$L -> {\n", r);
        lambda.indent();
        lambda.add("$T __result = new $T();\n", resultClassName, resultClassName);

        for (VariableElement field : fields) {
            String name = field.getSimpleName().toString();
            String setter = "set" + MapperUtil.capitalize(name);
            TypeMirror type = field.asType();
            CodeBlock extraction = generateValueExtraction(r, name, type, env);

            if (type.getKind().isPrimitive()) {
                lambda.add("__result.$L($L);\n", setter, extraction);
            } else {
                lambda.add("if (!$L.get($S).isNull()) __result.$L($L);\n", r, name, setter, extraction);
            }
        }

        lambda.add("return __result;\n");
        lambda.unindent();
        lambda.add("}");
        return lambda.build();
    }

    /**
     * Reads a column of the record {@code r} as the given component type. A NULL or missing column gives
     * the default value of a primitive component and {@code null} otherwise.
     */
    private static CodeBlock generateValueExtraction(String r, String columnName, TypeMirror type,
            ProcessingEnvironment env) {
        Types types = env.getTypeUtils();
        CodeBlock value = CodeBlock.of("$L.get($S)", r, columnName);

        // Primitives: the default value for NULL / missing columns
        if (type.getKind().isPrimitive()) {
            CodeBlock read = type.getKind() == TypeKind.CHAR
                    ? CodeBlock.of("($L.asString().isEmpty() ? '\\0' : $L.asString().charAt(0))", value, value)
                    : ValueCodec.read(type, value, types).orElseThrow();
            String defaultValue = switch (type.getKind()) {
                case BOOLEAN -> "false";
                case LONG -> "0L";
                case FLOAT -> "0f";
                case DOUBLE -> "0d";
                case CHAR -> "'\\0'";
                case INT -> "0";
                default -> "(" + type.getKind().name().toLowerCase(Locale.ROOT) + ") 0";
            };
            return CodeBlock.of("($L.isNull() ? $L : $L)", value, defaultValue, read);
        }

        CodeBlock conversion = ValueCodec.read(type, value, types).orElse(null);
        if (conversion == null) {
            MapperUtil.CollectionKind kind = MapperUtil.collectionKind(type, types, env.getElementUtils());
            java.util.Optional<TypeMirror> element = MapperUtil.elementType(type);
            if (kind != MapperUtil.CollectionKind.NONE && element.isPresent()
                    && ValueCodec.supports(element.get(), types)) {
                conversion = CodeBlock.of("new $T<>($L.asList(__v -> $L))", kind.implementation(), value,
                        ValueCodec.read(element.get(), CodeBlock.of("__v"), types).orElseThrow());
            } else if (MapperUtil.isOfType(type, "java.lang.Character", types, env.getElementUtils())) {
                conversion = CodeBlock.of("($L.asString().isEmpty() ? null : $L.asString().charAt(0))", value, value);
            } else if (MapperUtil.isOfType(type, "java.lang.Object", types, env.getElementUtils())) {
                conversion = CodeBlock.of("$L.asObject()", value);
            } else {
                conversion = CodeBlock.of("($T) $L.asObject()", TypeName.get(type), value);
            }
        }

        return CodeBlock.of("$L.isNull() ? null : $L", value, conversion);
    }

    private static TypeMirror getResultClassMirror(Query q) {
        try {
            q.resultClass();
            return null;
        } catch (MirroredTypeException mte) {
            return mte.getTypeMirror();
        }
    }

    // ========================= Existing Methods =========================

    private static MethodSpec buildWriteOnlyMethod(
            boolean reactive,
            MethodSpec.Builder mb,
            Names names,
            CodeBlock params) {

        if (reactive) {
            mb.returns(ParameterizedTypeName.get(
                    ClassName.get("io.smallrye.mutiny", "Uni"),
                    ClassName.get(Void.class)));
            mb.addStatement("return execute($L, $L)", names.cypher(), params);
        } else {
            mb.returns(TypeName.VOID);
            mb.addStatement("execute($L, $L)", names.cypher(), params);
        }
        return mb.build();
    }

    /**
     * Scalar methods read the first column of the first row. A missing row or a NULL value gives
     * {@code false} / {@code 0} for BOOLEAN / LONG and {@code null} for STRING / SCALAR.
     */
    private static MethodSpec buildScalarMethod(
            boolean reactive,
            MethodSpec.Builder mb,
            String repoCall,
            ReturnType returnType,
            Names names,
            CodeBlock params) {

        TypeName scalarType;

        switch (returnType) {
            case BOOLEAN -> scalarType = TypeName.BOOLEAN;
            case LONG -> scalarType = TypeName.LONG;
            case STRING -> scalarType = ClassName.get(String.class);
            default -> scalarType = TypeName.get(Object.class);
        }

        if (reactive) {
            mb.returns(ParameterizedTypeName.get(
                    ClassName.get("io.smallrye.mutiny", "Uni"),
                    scalarType.box()));
        } else {
            mb.returns(scalarType);
        }

        String r = names.record();
        String defaultValue = switch (returnType) {
            case BOOLEAN -> "false";
            case LONG -> "0L";
            default -> null;
        };
        // The reactive repository maps rows with Multi.map, which rejects null: a NULL value is mapped to
        // the default there; the blocking variant maps it to null and applies the default afterwards.
        String nullValue = reactive && defaultValue != null ? defaultValue : "null";
        CodeBlock mapperLambda = switch (returnType) {
            case BOOLEAN -> CodeBlock.of("$L -> $L.get(0).isNull() ? $L : $L.get(0).asBoolean()", r, r, nullValue, r);
            case LONG -> CodeBlock.of("$L -> $L.get(0).isNull() ? $L : $L.get(0).asLong()", r, r, nullValue, r);
            case STRING -> CodeBlock.of("$L -> $L.get(0).isNull() ? null : $L.get(0).asString()", r, r, r);
            default -> CodeBlock.of("$L -> $L.get(0).asObject()", r, r);
        };
        CodeBlock call = CodeBlock.of("$L($L, $L, $L)", repoCall, names.cypher(), params, mapperLambda);

        if (defaultValue == null) {
            mb.addStatement("return $L", call);
        } else if (reactive) {
            mb.addStatement("return $L.onItem().ifNull().continueWith($L)", call, defaultValue);
        } else {
            mb.addStatement("$T __value = $L", scalarType.box(), call);
            mb.addStatement("return __value == null ? $L : __value", defaultValue);
        }

        return mb.build();
    }

    private static CodeBlock buildMapArgs(
            List<String> paramNames,
            Names names,
            Map<String, TypeName> explicitTypes,
            TypeElement entityType,
            ProcessingEnvironment env) {

        CodeBlock.Builder cb = CodeBlock.builder();
        boolean first = true;

        for (String cypherName : paramNames) {
            if (!first)
                cb.add(", ");
            cb.add("$S, ", cypherName);
            String p = names.java(cypherName);

            TypeName t = explicitTypes.get(cypherName);
            VariableElement field = findField(entityType, cypherName);

            if (t != null) {
                Optional<TypeHandler> handler = TypeHandlerRegistry.findHandler(t.toString());
                if (handler.isPresent()) {
                    cb.add(handler.get().generateParameterConversion(p));
                } else if (isEnum(t.toString(), env)) {
                    // stored like the entity field of that name if it has the same type
                    cb.add(EnumTypeHandler.conversion(p, storedAs(field, t, env)));
                } else {
                    cb.add("$L", p);
                }
            } else if (field != null) {
                Optional<TypeHandler> handler = TypeHandlerRegistry.findHandler(field, env.getTypeUtils(),
                        env.getElementUtils());
                if (handler.isPresent()) {
                    cb.add(handler.get().generateParameterConversion(field, p));
                } else {
                    cb.add("$L", p);
                }
            } else {
                cb.add("$L", p);
            }

            first = false;
        }

        return cb.build();
    }

    private static boolean isEnum(String canonicalName, ProcessingEnvironment env) {
        TypeElement type = env.getElementUtils().getTypeElement(canonicalName);
        return type != null && type.getKind() == ElementKind.ENUM;
    }

    /**
     * How an enum parameter of the given type is stored: like the entity field of the same name and type if
     * there is one, by name otherwise.
     */
    private static EnumType storedAs(VariableElement field, TypeName type, ProcessingEnvironment env) {
        if (field != null && TypeName.get(env.getTypeUtils().erasure(field.asType())).equals(type)) {
            return EnumTypeHandler.storedAs(field);
        }
        return EnumType.STRING;
    }

    private static VariableElement findField(TypeElement entityType, String paramName) {
        String pLower = paramName.toLowerCase(Locale.ROOT);
        for (VariableElement field : MapperUtil.collectFields(entityType)) {
            if (field.getSimpleName().toString().toLowerCase(Locale.ROOT).equals(pLower)) {
                return field;
            }
        }
        return null;
    }

    /**
     * The type of a parameter: that of the entity field (inherited ones included) or getter of the same
     * name, {@code Object} otherwise.
     */
    private static TypeName resolveParamType(TypeElement entityType, String paramName, ProcessingEnvironment env) {
        VariableElement field = findField(entityType, paramName);
        if (field != null) {
            return TypeName.get(MapperUtil.typeOf(field));
        }
        String getter = "get" + paramName.toLowerCase(Locale.ROOT);
        for (ExecutableElement m : ElementFilter.methodsIn(env.getElementUtils().getAllMembers(entityType))) {
            if (m.getParameters().isEmpty() && m.getSimpleName().toString().toLowerCase(Locale.ROOT).equals(getter)
                    && m.getReturnType().getKind() != TypeKind.VOID
                    && !"java.lang.Object".contentEquals(((TypeElement) m.getEnclosingElement()).getQualifiedName())) {
                return TypeName.get(m.getReturnType());
            }
        }
        return TypeName.get(Object.class);
    }

    private static TypeName getTypeFromAnnotation(Query.Param param) {
        try {
            return TypeName.get(param.type());
        } catch (MirroredTypeException mte) {
            return TypeName.get(mte.getTypeMirror());
        }
    }

    static boolean hasReturn(String cypher) {
        return stripStringLiterals(cypher).toUpperCase(Locale.ROOT).matches("(?s).*\\bRETURN\\b.*");
    }

    static boolean hasWriteClause(String cypher) {
        return stripStringLiterals(cypher).toUpperCase(Locale.ROOT)
                .matches("(?s).*\\b(CREATE|MERGE|SET|DELETE|DETACH|REMOVE)\\b.*");
    }

    static List<String> extractParamNames(String cypher) {
        Matcher matcher = PARAM_PATTERN.matcher(stripStringLiterals(cypher));
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        while (matcher.find()) {
            seen.add(matcher.group(1));
        }
        return new ArrayList<>(seen);
    }

    /**
     * Replaces the contents of single- and double-quoted Cypher string literals with spaces so that
     * keyword/parameter detection ({@link #hasReturn}, {@link #hasWriteClause}, {@link #extractParamNames})
     * is not fooled by literals that contain words like {@code DELETE} or {@code $foo}. Length is
     * preserved to keep the logic simple; only the characters inside literals are blanked out.
     */
    static String stripStringLiterals(String cypher) {
        StringBuilder sb = new StringBuilder(cypher.length());
        char quote = 0;
        boolean escaped = false;
        for (int i = 0; i < cypher.length(); i++) {
            char c = cypher.charAt(i);
            if (quote != 0) {
                if (escaped) {
                    escaped = false;
                    sb.append(' ');
                } else if (c == '\\') {
                    escaped = true;
                    sb.append(' ');
                } else if (c == quote) {
                    quote = 0;
                    sb.append(c);
                } else {
                    sb.append(' ');
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
                sb.append(c);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
