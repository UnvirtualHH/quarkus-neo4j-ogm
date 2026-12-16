package de.prgrm.quarkus.neo4j.ogm.processor;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.*;
import javax.lang.model.type.MirroredTypeException;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;

import com.palantir.javapoet.*;

import de.prgrm.quarkus.neo4j.ogm.processor.types.EnumTypeHandler;
import de.prgrm.quarkus.neo4j.ogm.processor.util.MapperUtil;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.EnumType;
import de.prgrm.quarkus.neo4j.ogm.runtime.enums.ReturnType;
import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.Enumerated;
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
                .addStatement("String query = $S", cypherQuery);

        for (String p : paramNames) {
            TypeName resolved = explicitTypes.getOrDefault(p, resolveParamType(entityType, p, env));
            mb.addParameter(resolved, p);
        }

        CodeBlock mapArgs = buildMapArgs(paramNames, explicitTypes, entityType, env);

        // --- Projection support: check for resultClass ---
        TypeMirror resultClassMirror = getResultClassMirror(q);
        boolean isProjection = resultClassMirror != null
                && resultClassMirror.getKind() != TypeKind.VOID;

        if (isProjection) {
            return buildProjectionMethod(reactive, mb, returnType, resultClassMirror,
                    hasWrite, hasRet, transactional, paramNames, mapArgs, env);
        }

        // --- Existing entity/scalar paths ---
        String repoCall;
        if (!transactional) {
            if (hasWrite && !hasRet) {
                repoCall = "execute";
                return buildWriteOnlyMethod(reactive, mb, repoCall, paramNames, mapArgs);
            } else if (hasWrite) {
                repoCall = (returnType == ReturnType.LIST) ? "executeQuery" : "executeReturning";
            } else {
                repoCall = (returnType == ReturnType.LIST) ? "query" : "querySingle";
            }
        } else {
            repoCall = (returnType == ReturnType.LIST) ? "executeQuery" : "executeReturning";
        }

        if (returnType == ReturnType.VOID) {
            return buildWriteOnlyMethod(reactive, mb, "executeQuery", paramNames, mapArgs);
        }

        if (returnType == ReturnType.BOOLEAN
                || returnType == ReturnType.LONG
                || returnType == ReturnType.STRING
                || returnType == ReturnType.SCALAR) {

            repoCall = "queryScalar";
            return buildScalarMethod(reactive, mb, repoCall, returnType, paramNames, mapArgs);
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
        ClassName mapClass = ClassName.get("java.util", "Map");
        if (paramNames.isEmpty()) {
            mb.addStatement("return $L(query, $T.of())" + suffix, repoCall, mapClass);
        } else {
            mb.addStatement("return $L(query, $T.of(" + mapArgs + "))" + suffix, repoCall, QUERY_PARAMETERS);
        }

        return mb.build();
    }

    // ========================= Projection Methods =========================

    private static MethodSpec buildProjectionMethod(
            boolean reactive,
            MethodSpec.Builder mb,
            ReturnType returnType,
            TypeMirror resultClassMirror,
            boolean hasWrite,
            boolean hasRet,
            boolean transactional,
            List<String> paramNames,
            CodeBlock mapArgs,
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
            mapperLambda = buildRecordMapperLambda(resultType, resultClassName, env);
        } else {
            mapperLambda = buildDtoMapperLambda(resultType, resultClassName, env);
        }

        // Build the return statement
        ClassName mapClass = ClassName.get("java.util", "Map");
        if (paramNames.isEmpty()) {
            mb.addStatement("return $L(query, $T.of(), $L)", repoCall, mapClass, mapperLambda);
        } else {
            mb.addStatement("return $L(query, $T.of(" + mapArgs + "), $L)", repoCall, QUERY_PARAMETERS, mapperLambda);
        }

        return mb.build();
    }

    private static CodeBlock buildRecordMapperLambda(
            TypeElement recordType,
            ClassName resultClassName,
            ProcessingEnvironment env) {

        List<? extends RecordComponentElement> components = recordType.getRecordComponents();

        CodeBlock.Builder lambda = CodeBlock.builder();
        lambda.add("r -> new $T(", resultClassName);

        for (int i = 0; i < components.size(); i++) {
            if (i > 0) {
                lambda.add(", ");
            }
            RecordComponentElement comp = components.get(i);
            String name = comp.getSimpleName().toString();
            TypeMirror type = comp.asType();
            lambda.add(generateValueExtraction(name, type));
        }

        lambda.add(")");
        return lambda.build();
    }

    private static CodeBlock buildDtoMapperLambda(
            TypeElement dtoType,
            ClassName resultClassName,
            ProcessingEnvironment env) {

        List<VariableElement> fields = ElementFilter.fieldsIn(dtoType.getEnclosedElements())
                .stream()
                .filter(f -> !f.getModifiers().contains(Modifier.STATIC))
                .toList();

        CodeBlock.Builder lambda = CodeBlock.builder();
        lambda.add("r -> {\n");
        lambda.indent();
        lambda.addStatement("$T _result = new $T()", resultClassName, resultClassName);

        for (VariableElement field : fields) {
            String name = field.getSimpleName().toString();
            String setter = "set" + MapperUtil.capitalize(name);
            TypeMirror type = field.asType();
            CodeBlock extraction = generateValueExtraction(name, type);

            if (type.getKind().isPrimitive()) {
                lambda.addStatement("_result.$L($L)", setter, extraction);
            } else {
                lambda.addStatement("if (!r.get($S).isNull()) _result.$L($L)", name, setter, extraction);
            }
        }

        lambda.addStatement("return _result");
        lambda.unindent();
        lambda.add("}");
        return lambda.build();
    }

    private static CodeBlock generateValueExtraction(String columnName, TypeMirror type) {
        // Strip type-use annotations (e.g. @NotNull) so record/DTO component types resolve cleanly.
        String fqcn = MapperUtil.stripAnnotations(type.toString());

        // Primitives — no null check needed
        if (type.getKind().isPrimitive()) {
            return switch (type.getKind()) {
                case INT -> CodeBlock.of("r.get($S).asInt()", columnName);
                case LONG -> CodeBlock.of("r.get($S).asLong()", columnName);
                case BOOLEAN -> CodeBlock.of("r.get($S).asBoolean()", columnName);
                case DOUBLE -> CodeBlock.of("r.get($S).asDouble()", columnName);
                case FLOAT -> CodeBlock.of("(float) r.get($S).asDouble()", columnName);
                case SHORT -> CodeBlock.of("(short) r.get($S).asInt()", columnName);
                case BYTE -> CodeBlock.of("(byte) r.get($S).asInt()", columnName);
                case CHAR -> CodeBlock.of("r.get($S).asString().charAt(0)", columnName);
                default -> CodeBlock.of("r.get($S).asObject()", columnName);
            };
        }

        // Object types — wrap with null check
        CodeBlock conversion = switch (fqcn) {
            case "java.lang.String" ->
                CodeBlock.of("r.get($S).asString()", columnName);
            case "java.lang.Integer" ->
                CodeBlock.of("r.get($S).asInt()", columnName);
            case "java.lang.Long" ->
                CodeBlock.of("r.get($S).asLong()", columnName);
            case "java.lang.Boolean" ->
                CodeBlock.of("r.get($S).asBoolean()", columnName);
            case "java.lang.Double" ->
                CodeBlock.of("r.get($S).asDouble()", columnName);
            case "java.lang.Float" ->
                CodeBlock.of("(float) r.get($S).asDouble()", columnName);
            case "java.util.UUID" ->
                CodeBlock.of("$T.fromString(r.get($S).asString())", java.util.UUID.class, columnName);
            case "java.time.LocalDate" ->
                CodeBlock.of("r.get($S).asLocalDate()", columnName);
            case "java.time.LocalDateTime" ->
                CodeBlock.of("r.get($S).asLocalDateTime()", columnName);
            case "java.time.Instant" ->
                CodeBlock.of("r.get($S).asZonedDateTime().toInstant()", columnName);
            default ->
                CodeBlock.of("($T) r.get($S).asObject()", ClassName.bestGuess(fqcn), columnName);
        };

        return CodeBlock.of("r.get($S).isNull() ? null : $L", columnName, conversion);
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
            String repoCall,
            List<String> paramNames,
            CodeBlock mapArgs) {

        ClassName mapClass = ClassName.get("java.util", "Map");

        if (reactive) {
            mb.returns(ParameterizedTypeName.get(
                    ClassName.get("io.smallrye.mutiny", "Uni"),
                    ClassName.get(Void.class)));

            // executeQuery streams a Multi; drain it and complete the Uni<Void>.
            String suffix = repoCall.equals("executeQuery") ? ".collect().asList().replaceWithVoid()" : "";
            if (paramNames.isEmpty()) {
                mb.addStatement("return $L(query, $T.of())" + suffix, repoCall, mapClass);
            } else {
                mb.addStatement("return $L(query, $T.of(" + mapArgs + "))" + suffix, repoCall, QUERY_PARAMETERS);
            }
        } else {
            mb.returns(TypeName.VOID);

            if (paramNames.isEmpty()) {
                mb.addStatement("$L(query, $T.of())", repoCall, mapClass);
            } else {
                mb.addStatement("$L(query, $T.of(" + mapArgs + "))", repoCall, QUERY_PARAMETERS);
            }
        }
        return mb.build();
    }

    private static MethodSpec buildScalarMethod(
            boolean reactive,
            MethodSpec.Builder mb,
            String repoCall,
            ReturnType returnType,
            List<String> paramNames,
            CodeBlock mapArgs) {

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

        ClassName mapClass = ClassName.get("java.util", "Map");

        String mapperLambda = switch (returnType) {
            case BOOLEAN -> "r -> r.get(0).asBoolean()";
            case LONG -> "r -> r.get(0).asLong()";
            case STRING -> "r -> r.get(0).asString()";
            default -> "r -> r.get(0).asObject()";
        };

        if (paramNames.isEmpty()) {
            mb.addStatement("return $L(query, $T.of(), $L)", repoCall, mapClass, mapperLambda);
        } else {
            mb.addStatement("return $L(query, $T.of(" + mapArgs + "), $L)", repoCall, QUERY_PARAMETERS, mapperLambda);
        }

        return mb.build();
    }

    private static CodeBlock buildMapArgs(
            List<String> paramNames,
            Map<String, TypeName> explicitTypes,
            TypeElement entityType,
            ProcessingEnvironment env) {

        CodeBlock.Builder cb = CodeBlock.builder();
        boolean first = true;

        for (String p : paramNames) {
            if (!first)
                cb.add(", ");
            cb.add("$S, ", p);

            TypeName t = explicitTypes.get(p);
            VariableElement field = findField(entityType, p);

            if (t != null) {
                Optional<TypeHandler> handler = TypeHandlerRegistry.findHandler(t.toString());
                if (handler.isPresent()) {
                    cb.add(handler.get().generateParameterConversion(p));
                } else if (isEnum(t.toString(), env)) {
                    // stored like the field of that name if it is an @Enumerated field of the same type
                    cb.add(EnumTypeHandler.conversion(p, storedAs(field, t, env)));
                } else {
                    cb.add("$L", p);
                }
            } else if (field != null) {
                Optional<TypeHandler> handler = TypeHandlerRegistry.findHandler(field, env.getTypeUtils(),
                        env.getElementUtils());
                if (handler.isPresent()) {
                    cb.add(handler.get().generateParameterConversion(field, p));
                } else if (isEnum(field.asType(), env)) {
                    cb.add(EnumTypeHandler.conversion(p, EnumType.STRING));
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

    private static boolean isEnum(TypeMirror type, ProcessingEnvironment env) {
        Element element = env.getTypeUtils().asElement(type);
        return element != null && element.getKind() == ElementKind.ENUM;
    }

    /**
     * How an enum parameter of the given type is stored: like the entity field of the same name if that is an
     * {@code @Enumerated} field of the same type, by name otherwise.
     */
    private static EnumType storedAs(VariableElement field, TypeName type, ProcessingEnvironment env) {
        if (field != null && field.getAnnotation(Enumerated.class) != null
                && TypeName.get(env.getTypeUtils().erasure(field.asType())).equals(type)) {
            return field.getAnnotation(Enumerated.class).value();
        }
        return EnumType.STRING;
    }

    private static VariableElement findField(TypeElement entityType, String paramName) {
        String pLower = paramName.toLowerCase(Locale.ROOT);
        for (VariableElement field : ElementFilter.fieldsIn(entityType.getEnclosedElements())) {
            if (field.getSimpleName().toString().toLowerCase(Locale.ROOT).equals(pLower)) {
                return field;
            }
        }
        return null;
    }

    private static TypeName resolveParamType(TypeElement entityType, String paramName, ProcessingEnvironment env) {
        String pLower = paramName.toLowerCase(Locale.ROOT);
        for (Element e : entityType.getEnclosedElements()) {
            String name = e.getSimpleName().toString().toLowerCase(Locale.ROOT);
            if (name.equals(pLower)) {
                return TypeName.get(e.asType());
            }
            if (e instanceof ExecutableElement exec && name.equals("get" + pLower)) {
                return TypeName.get(exec.getReturnType());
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
