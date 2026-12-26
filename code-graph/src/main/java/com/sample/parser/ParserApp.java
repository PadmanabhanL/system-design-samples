package com.sample.parser;

import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.sample.parser.bo.MethodDetail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ParserApp {


    public static final String SOURCE_PATH = "D:\\Practice\\system-design-samples\\BitCask\\";

    public static void main(String[] args) {

        StaticJavaParser.getParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21);

        Map<NodeType, Set<MethodDetail>> ndoeTypeFileDetailSetMap = new ConcurrentHashMap<>();

        try {
            Files.walk(Path.of(SOURCE_PATH)).filter(file -> file.getFileName().toString().endsWith(".java")).forEach(file -> {
                try {
                    String content = Files.readString(file.toAbsolutePath());

                    CompilationUnit cu = StaticJavaParser.parse(content);

                    MethodDetail methodDetail = new MethodDetail();

                    cu.findAll(MethodDeclaration.class).forEach(method -> {
                        methodDetail.setPackageName(method.getClass().getPackageName());
                        methodDetail.setClassName(method.getClass().getName());
                        methodDetail.setFileName(file.getFileName().toString());
                        methodDetail.setMethodName(method.getNameAsString());
                        methodDetail.setMethodType(method.getTypeAsString());
                        methodDetail.setDeclaration(method.getDeclarationAsString());
                        methodDetail.getAnnotations().addAll(method.getAnnotations());
                        Set<MethodDetail> methodDetails = ndoeTypeFileDetailSetMap.get(NodeType.METHOD_DECLARATION);
                        methodDetails.add(methodDetail);

                    });

                    cu.findAll(MethodCallExpr.class).forEach(method -> {
                        methodDetail.setPackageName(method.getClass().getPackageName());
                        methodDetail.setClassName(method.getClass().getName());
                        methodDetail.setFileName(file.getFileName().toString());
                        methodDetail.setMethodName(method.getNameAsString());
                       /* method.get
                        methodDetail.setMethodType(method.getTypeAsString());
                        methodDetail.setDeclaration(method.getDeclarationAsString());
                        methodDetail.getAnnotations().addAll(method.getAnnotations());
                        Set<MethodDetail> methodDetails = ndoeTypeFileDetailSetMap.get(NodeType.METHOD_CALL_EXPR);
                        methodDetails.add(methodDetail);*/
                    });

                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
        } catch (IOException e) {
            throw new RuntimeException(e);
        }



        // 2. Find and print all method names and their return types


    }
}
