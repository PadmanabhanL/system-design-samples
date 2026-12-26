package com.sample.parser.bo;

import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.expr.AnnotationExpr;

public class MethodDetail {

    private String fileName;

    private String methodName;

    private String packageName;

    private String className;

    private String methodType;

    private String declaration;

    private NodeList<AnnotationExpr> annotations;

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getMethodName() {
        return methodName;
    }

    public void setMethodName(String methodName) {
        this.methodName = methodName;
    }

    public String getPackageName() {
        return packageName;
    }

    public void setPackageName(String packageName) {
        this.packageName = packageName;
    }

    public String getClassName() {
        return className;
    }

    public void setClassName(String className) {
        this.className = className;
    }

    public String getMethodType() {
        return methodType;
    }

    public void setMethodType(String methodType) {
        this.methodType = methodType;
    }

    public String getDeclaration() {
        return declaration;
    }

    public void setDeclaration(String declaration) {
        this.declaration = declaration;
    }

    public NodeList<AnnotationExpr> getAnnotations() {
        return annotations;
    }

    public void setAnnotations(NodeList<AnnotationExpr> annotations) {
        this.annotations = annotations;
    }

    @Override
    public String toString() {
        final StringBuilder sb = new StringBuilder("MethodDetail{");
        sb.append("fileName='").append(fileName).append('\'');
        sb.append(", methodName='").append(methodName).append('\'');
        sb.append(", packageName='").append(packageName).append('\'');
        sb.append(", className='").append(className).append('\'');
        sb.append(", methodType='").append(methodType).append('\'');
        sb.append(", declaration='").append(declaration).append('\'');
        sb.append(", annotations=").append(annotations);
        sb.append('}');
        return sb.toString();
    }
}
