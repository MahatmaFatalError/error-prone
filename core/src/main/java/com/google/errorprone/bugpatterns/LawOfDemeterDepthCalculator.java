/*
 * Copyright 2026 The Error Prone Authors.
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

package com.google.errorprone.bugpatterns;

import static com.google.errorprone.util.ASTHelpers.getReceiver;
import static com.google.errorprone.util.ASTHelpers.getReceiverType;
import static com.google.errorprone.util.ASTHelpers.getReturnType;
import static com.google.errorprone.util.ASTHelpers.getSymbol;
import static com.google.errorprone.util.ASTHelpers.getType;
import static com.google.errorprone.util.ASTHelpers.isSubtype;

import com.google.errorprone.VisitorState;
import com.google.errorprone.suppliers.Supplier;
import com.google.errorprone.suppliers.Suppliers;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.TypeCastTree;
import com.sun.tools.javac.code.Symbol;
import com.sun.tools.javac.code.Symbol.MethodSymbol;
import com.sun.tools.javac.code.Symbol.VarSymbol;
import com.sun.tools.javac.code.Type;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;

/** Computes acquaintance depth for {@link LawOfDemeter}. */
final class LawOfDemeterDepthCalculator {

  private final List<Supplier<Type>> transparentTypeSuppliers;
  private final List<Supplier<Type>> valueTypeSuppliers;
  private final Set<String> exemptAnnotations;
  private final Set<String> exemptClassPatterns;

  LawOfDemeterDepthCalculator(
      Set<String> transparentTypes,
      Set<String> valueTypes,
      Set<String> exemptAnnotations,
      Set<String> exemptClassPatterns) {
    this.transparentTypeSuppliers =
        transparentTypes.stream().map(Suppliers::typeFromString).toList();
    this.valueTypeSuppliers = valueTypes.stream().map(Suppliers::typeFromString).toList();
    this.exemptAnnotations = exemptAnnotations;
    this.exemptClassPatterns = exemptClassPatterns;
  }

  int computeDepth(
      ExpressionTree expression, Map<VarSymbol, Integer> variableDepths, VisitorState state) {
    if (expression == null) {
      return 0;
    }
    return switch (expression) {
      case IdentifierTree id -> computeIdentifierDepth(id, variableDepths);
      case MethodInvocationTree invocation ->
          computeMethodInvocationDepth(invocation, variableDepths, state);
      case NewClassTree ignored -> 0;
      case MemberSelectTree memberSelect ->
          computeMemberSelectDepth(memberSelect, variableDepths, state);
      case ParenthesizedTree paren -> computeDepth(paren.getExpression(), variableDepths, state);
      case TypeCastTree cast -> computeDepth(cast.getExpression(), variableDepths, state);
      default -> 0;
    };
  }

  private int computeIdentifierDepth(IdentifierTree id, Map<VarSymbol, Integer> variableDepths) {
    Symbol symbol = getSymbol(id);
    if (symbol == null) {
      return 0;
    }
    if (isThisOrSuper(id)) {
      return 0;
    }
    if (symbol instanceof VarSymbol varSymbol) {
      if (isParameter(varSymbol) || isField(varSymbol)) {
        return 0;
      }
      return variableDepths.getOrDefault(varSymbol, 0);
    }
    return 0;
  }

  private int computeMethodInvocationDepth(
      MethodInvocationTree invocation, Map<VarSymbol, Integer> variableDepths, VisitorState state) {
    Symbol sym = getSymbol(invocation);
    if (!(sym instanceof MethodSymbol methodSymbol)) {
      return 0;
    }
    if (methodSymbol.isStatic()) {
      return 0;
    }
    ExpressionTree receiver = getReceiver(invocation);
    if (receiver == null || isThisOrSuperExpression(receiver)) {
      return 0;
    }
    int receiverDepth = computeDepth(receiver, variableDepths, state);
    if (isExemptCall(invocation, receiver, state)) {
      return receiverDepth;
    }
    return receiverDepth + 1;
  }

  private int computeMemberSelectDepth(
      MemberSelectTree memberSelect, Map<VarSymbol, Integer> variableDepths, VisitorState state) {
    Symbol symbol = getSymbol(memberSelect);
    if (symbol != null && symbol.getKind() == ElementKind.FIELD) {
      ExpressionTree receiver = memberSelect.getExpression();
      if (isThisOrSuperExpression(receiver)) {
        return 0;
      }
      return computeDepth(receiver, variableDepths, state);
    }
    return computeDepth(memberSelect.getExpression(), variableDepths, state);
  }

  boolean isExemptCall(
      MethodInvocationTree invocation, ExpressionTree receiver, VisitorState state) {
    return isFluentCall(invocation, state)
        || isTransparentType(receiver, state)
        || isValueType(receiver, state)
        || isBuilderAnnotated(receiver, state)
        || isExemptByClassPattern(receiver);
  }

  boolean isFluentCall(MethodInvocationTree invocation, VisitorState state) {
    Type returnType = getReturnType(invocation);
    Type receiverType = getReceiverType(invocation);
    if (returnType == null || receiverType == null) {
      return false;
    }
    return isSubtype(returnType, receiverType, state);
  }

  private boolean isTransparentType(ExpressionTree receiver, VisitorState state) {
    Type type = getType(receiver);
    if (type == null) {
      return false;
    }
    for (var supplier : transparentTypeSuppliers) {
      Type targetType = supplier.get(state);
      if (targetType != null && isSubtype(type, targetType, state)) {
        return true;
      }
    }
    return false;
  }

  private boolean isValueType(ExpressionTree receiver, VisitorState state) {
    Type type = getType(receiver);
    if (type == null) {
      return false;
    }
    for (var supplier : valueTypeSuppliers) {
      Type targetType = supplier.get(state);
      if (targetType != null && isSubtype(type, targetType, state)) {
        return true;
      }
    }
    return false;
  }

  private boolean isBuilderAnnotated(ExpressionTree receiver, VisitorState state) {
    Type type = getType(receiver);
    if (type == null || type.tsym == null) {
      return false;
    }
    for (var annotation : type.tsym.getAnnotationMirrors()) {
      Element annoElement = annotation.getAnnotationType().asElement();
      if (annoElement instanceof TypeElement te
          && exemptAnnotations.contains(te.getQualifiedName().toString())) {
        return true;
      }
    }
    return false;
  }

  private boolean isExemptByClassPattern(ExpressionTree receiver) {
    Type type = getType(receiver);
    if (type == null || type.tsym == null) {
      return false;
    }
    String className = type.tsym.getSimpleName().toString();
    for (String pattern : exemptClassPatterns) {
      if (matchesGlob(className, pattern)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isThisOrSuper(IdentifierTree id) {
    String name = id.getName().toString();
    return "this".equals(name) || "super".equals(name);
  }

  private static boolean isThisOrSuperExpression(ExpressionTree expr) {
    while (true) {
      if (expr instanceof ParenthesizedTree paren) {
        expr = paren.getExpression();
      } else if (expr instanceof TypeCastTree cast) {
        expr = cast.getExpression();
      } else {
        break;
      }
    }
    if (expr instanceof IdentifierTree id) {
      return isThisOrSuper(id);
    }
    if (expr instanceof MemberSelectTree memberSelect) {
      String name = memberSelect.getIdentifier().toString();
      return "this".equals(name) || "super".equals(name);
    }
    return false;
  }

  private static boolean isParameter(VarSymbol symbol) {
    return symbol.getKind() == ElementKind.PARAMETER;
  }

  private static boolean isField(VarSymbol symbol) {
    return symbol.getKind() == ElementKind.FIELD;
  }

  /**
   * Returns whether {@code name} matches {@code pattern}. Supported syntax: a leading or trailing
   * {@code *} acts as a wildcard ({@code *Builder}, {@code Abstract*}); both ends wildcarded
   * ({@code *Foo*}) is a contains-match; otherwise an exact match is required.
   */
  static boolean matchesGlob(String name, String pattern) {
    if (pattern.startsWith("*") && pattern.endsWith("*")) {
      return name.contains(pattern.substring(1, pattern.length() - 1));
    } else if (pattern.startsWith("*")) {
      return name.endsWith(pattern.substring(1));
    } else if (pattern.endsWith("*")) {
      return name.startsWith(pattern.substring(0, pattern.length() - 1));
    }
    return name.equals(pattern);
  }
}
