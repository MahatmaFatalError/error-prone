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

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.errorprone.BugPattern.SeverityLevel.WARNING;
import static com.google.errorprone.matchers.Description.NO_MATCH;
import static com.google.errorprone.util.ASTHelpers.getReceiver;
import static com.google.errorprone.util.ASTHelpers.getSymbol;

import com.google.common.collect.ImmutableSet;
import com.google.errorprone.BugPattern;
import com.google.errorprone.ErrorProneFlags;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker.ClassTreeMatcher;
import com.google.errorprone.bugpatterns.BugChecker.MethodTreeMatcher;
import com.google.errorprone.bugpatterns.BugChecker.VariableTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreeScanner;
import com.sun.tools.javac.code.Symbol;
import com.sun.tools.javac.code.Symbol.MethodSymbol;
import com.sun.tools.javac.code.Symbol.VarSymbol;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;
import javax.lang.model.element.ElementKind;

/** A {@link BugChecker}; see the associated {@link BugPattern} annotation for details. */
@BugPattern(
    summary =
        "Law of Demeter violation: method called on object beyond configured acquaintance depth",
    severity = WARNING)
public final class LawOfDemeter extends BugChecker
    implements MethodTreeMatcher, VariableTreeMatcher, ClassTreeMatcher {

  private static final int DEFAULT_THRESHOLD = 1;
  private static final ImmutableSet<String> DEFAULT_TRANSPARENT_TYPES =
      ImmutableSet.of(
          "java.util.Collection",
          "java.util.Map",
          "java.util.stream.Stream",
          "java.util.stream.BaseStream",
          "java.util.Optional",
          "java.util.Iterator",
          "com.google.common.collect.ImmutableCollection.Builder");
  private static final ImmutableSet<String> DEFAULT_VALUE_TYPES =
      ImmutableSet.of(
          "java.math.BigDecimal",
          "java.math.BigInteger",
          "java.time.Duration",
          "java.time.Instant",
          "java.time.LocalDate",
          "java.time.LocalDateTime",
          "java.time.LocalTime",
          "java.time.OffsetDateTime",
          "java.time.Period",
          "java.time.ZonedDateTime");
  private static final ImmutableSet<String> DEFAULT_EXEMPT_ANNOTATIONS =
      ImmutableSet.of("com.google.auto.value.AutoValue.Builder", "lombok.Builder");
  private static final ImmutableSet<String> DEFAULT_EXEMPT_CLASS_PATTERNS =
      ImmutableSet.of("*Builder");

  static final String THRESHOLD_FLAG_NAME = "LawOfDemeter:Threshold";
  static final String EXEMPT_TRANSPARENT_TYPES_FLAG_NAME =
      "LawOfDemeter:ExemptTransparentTypes";
  static final String EXEMPT_VALUE_TYPES_FLAG_NAME = "LawOfDemeter:ExemptValueTypes";
  static final String EXEMPT_ANNOTATIONS_FLAG_NAME = "LawOfDemeter:ExemptAnnotations";
  static final String EXEMPT_CLASS_PATTERNS_FLAG_NAME = "LawOfDemeter:ExemptClassPatterns";

  private final int threshold;
  private final LawOfDemeterDepthCalculator depthCalculator;

  @Inject
  LawOfDemeter(ErrorProneFlags flags) {
    this.threshold = flags.getInteger(THRESHOLD_FLAG_NAME).orElse(DEFAULT_THRESHOLD);
    checkArgument(
        threshold >= 1, "%s (%s) must be >= 1", THRESHOLD_FLAG_NAME, threshold);
    Set<String> transparentTypes =
        getSetOrDefault(flags, EXEMPT_TRANSPARENT_TYPES_FLAG_NAME, DEFAULT_TRANSPARENT_TYPES);
    Set<String> valueTypes =
        getSetOrDefault(flags, EXEMPT_VALUE_TYPES_FLAG_NAME, DEFAULT_VALUE_TYPES);
    Set<String> exemptAnnotations =
        getSetOrDefault(flags, EXEMPT_ANNOTATIONS_FLAG_NAME, DEFAULT_EXEMPT_ANNOTATIONS);
    Set<String> exemptClassPatterns =
        getSetOrDefault(flags, EXEMPT_CLASS_PATTERNS_FLAG_NAME, DEFAULT_EXEMPT_CLASS_PATTERNS);
    this.depthCalculator =
        new LawOfDemeterDepthCalculator(
            transparentTypes, valueTypes, exemptAnnotations, exemptClassPatterns);
  }

  private static Set<String> getSetOrDefault(
      ErrorProneFlags flags, String key, ImmutableSet<String> defaultValue) {
    if (flags.get(key).isPresent()) {
      return flags.getSetOrEmpty(key);
    }
    return defaultValue;
  }

  @Override
  public Description matchMethod(MethodTree tree, VisitorState state) {
    if (tree.getBody() == null) {
      return NO_MATCH;
    }
    Map<VarSymbol, Integer> variableDepths = new HashMap<>();
    scanForViolations(tree.getBody(), variableDepths, state);
    return NO_MATCH;
  }

  @Override
  public Description matchClass(ClassTree tree, VisitorState state) {
    for (Tree member : tree.getMembers()) {
      if (member instanceof BlockTree block) {
        Map<VarSymbol, Integer> variableDepths = new HashMap<>();
        scanForViolations(block, variableDepths, state);
      }
    }
    return NO_MATCH;
  }

  @Override
  public Description matchVariable(VariableTree tree, VisitorState state) {
    if (tree.getInitializer() == null) {
      return NO_MATCH;
    }
    Symbol symbol = getSymbol(tree);
    if (!(symbol instanceof VarSymbol varSymbol) || varSymbol.getKind() != ElementKind.FIELD) {
      return NO_MATCH;
    }
    Map<VarSymbol, Integer> variableDepths = new HashMap<>();
    scanForViolations(tree.getInitializer(), variableDepths, state);
    return NO_MATCH;
  }

  private void scanForViolations(
      Tree subtree, Map<VarSymbol, Integer> variableDepths, VisitorState state) {
    new TreeScanner<Void, Void>() {
      @Override
      public Void visitVariable(VariableTree node, Void unused) {
        Symbol symbol = getSymbol(node);
        if (symbol instanceof VarSymbol varSymbol && node.getInitializer() != null) {
          int depth = depthCalculator.computeDepth(node.getInitializer(), variableDepths, state);
          variableDepths.put(varSymbol, depth);
        }
        return super.visitVariable(node, unused);
      }

      @Override
      public Void visitAssignment(AssignmentTree node, Void unused) {
        Symbol symbol = getSymbol(node.getVariable());
        if (symbol instanceof VarSymbol varSymbol) {
          int depth = depthCalculator.computeDepth(node.getExpression(), variableDepths, state);
          variableDepths.put(varSymbol, depth);
        }
        return super.visitAssignment(node, unused);
      }

      @Override
      public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
        Symbol sym = getSymbol(node);
        if (sym instanceof MethodSymbol methodSymbol && !methodSymbol.isStatic()) {
          ExpressionTree receiver = getReceiver(node);
          if (receiver != null) {
            int receiverDepth = depthCalculator.computeDepth(receiver, variableDepths, state);
            if (receiverDepth >= threshold
                && !depthCalculator.isExemptCall(node, receiver, state)) {
              String methodName = methodSymbol.getSimpleName().toString();
              Description violation =
                  buildDescription(node)
                      .setMessage(
                          String.format(
                              "Law of Demeter violation: method '%s()' called on object with"
                                  + " acquaintance depth %d (threshold: %d).",
                              methodName, receiverDepth, threshold))
                      .build();
              state.reportMatch(violation);
            }
          }
        }
        return super.visitMethodInvocation(node, unused);
      }
    }.scan(subtree, null);
  }
}
