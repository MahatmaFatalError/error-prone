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

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import com.google.common.collect.ImmutableMap;
import com.google.errorprone.CompilationTestHelper;
import com.google.errorprone.ErrorProneFlags;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public final class LawOfDemeterTest {

  private final CompilationTestHelper testHelper =
      CompilationTestHelper.newInstance(LawOfDemeter.class, getClass());

  @Test
  public void chainedCallOnReturnedObject_finding() {
    testHelper
        .addSourceLines(
            "Test.java",
            """
            class Order {
              Customer getCustomer() {
                return null;
              }
            }

            class Customer {
              String getName() {
                return null;
              }
            }

            class Test {
              void process(Order order) {
                // BUG: Diagnostic contains: Law of Demeter violation
                order.getCustomer().getName();
              }
            }
            """)
        .doTest();
  }

  @Test
  public void directCallOnParameter_noFinding() {
    testHelper
        .addSourceLines(
            "Test.java",
            """
            class Order {
              void validate() {}
            }

            class Test {
              void process(Order order) {
                order.validate();
              }
            }
            """)
        .doTest();
  }

  @Test
  public void chainStoredInLocal_finding() {
    testHelper
        .addSourceLines(
            "Test.java",
            """
            class Order {
              Customer getCustomer() {
                return null;
              }
            }

            class Customer {
              String getName() {
                return null;
              }
            }

            class Test {
              void process(Order order) {
                Customer customer = order.getCustomer();
                // BUG: Diagnostic contains: Law of Demeter violation
                customer.getName();
              }
            }
            """)
        .doTest();
  }

  @Test
  public void reassignedLocal_finding() {
    testHelper
        .addSourceLines(
            "Test.java",
            """
            class A {
              B getB() {
                return null;
              }
            }

            class B {
              void doThing() {}
            }

            class Test {
              void process(A a) {
                B b;
                b = a.getB();
                // BUG: Diagnostic contains: Law of Demeter violation
                b.doThing();
              }
            }
            """)
        .doTest();
  }

  @Test
  public void staticFactory_noFinding() {
    testHelper
        .addSourceLines(
            "Test.java",
            """
            import java.util.List;

            class Test {
              void process() {
                List.of(1, 2, 3).size();
              }
            }
            """)
        .doTest();
  }

  @Test
  public void fluentBuilder_noFinding() {
    testHelper
        .addSourceLines(
            "Test.java",
            """
            class Builder {
              Builder setFoo(String value) {
                return this;
              }

              Builder setBar(String value) {
                return this;
              }

              Object build() {
                return null;
              }
            }

            class Test {
              void process(Builder builder) {
                builder.setFoo("x").setBar("y").build();
              }
            }
            """)
        .doTest();
  }

  @Test
  public void streamAndOptionalChains_noFinding() {
    testHelper
        .addSourceLines(
            "Test.java",
            """
            import java.util.List;
            import java.util.Optional;

            class Test {
              long streamCount(List<String> xs) {
                return xs.stream().filter(x -> !x.isEmpty()).count();
              }

              int optionalLength(Optional<String> value) {
                return value.map(String::trim).orElse("").length();
              }
            }
            """)
        .doTest();
  }

  @Test
  public void thresholdFlagAllowsShallowerChains() {
    CompilationTestHelper.newInstance(LawOfDemeter.class, getClass())
        .setArgs("-XepOpt:LawOfDemeter:Threshold=2")
        .addSourceLines(
            "Test.java",
            """
            class Order {
              Customer getCustomer() {
                return null;
              }
            }

            class Customer {
              String getName() {
                return null;
              }
            }

            class Test {
              void process(Order order) {
                order.getCustomer().getName();
              }
            }
            """)
        .doTest();
  }

  @Test
  public void thresholdFlagStillReportsDeeperChains() {
    CompilationTestHelper.newInstance(LawOfDemeter.class, getClass())
        .setArgs("-XepOpt:LawOfDemeter:Threshold=2")
        .addSourceLines(
            "Test.java",
            """
            class A {
              B getB() {
                return null;
              }
            }

            class B {
              C getC() {
                return null;
              }
            }

            class C {
              void act() {}
            }

            class Test {
              void process(A a) {
                // BUG: Diagnostic contains: Law of Demeter violation
                a.getB().getC().act();
              }
            }
            """)
        .doTest();
  }

  @Test
  public void exemptClassPatternFlag() {
    CompilationTestHelper.newInstance(LawOfDemeter.class, getClass())
        .setArgs("-XepOpt:LawOfDemeter:ExemptClassPatterns=My*")
        .addSourceLines(
            "Test.java",
            """
            class MyFluent {
              Object finish() {
                return null;
              }
            }

            class Factory {
              MyFluent create() {
                return null;
              }
            }

            class Test {
              void process(Factory factory) {
                factory.create().finish();
              }
            }
            """)
        .doTest();
  }

  @Test
  public void invalidThresholdFlag() {
    IllegalArgumentException thrown =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new LawOfDemeter(
                    ErrorProneFlags.fromMap(ImmutableMap.of("LawOfDemeter:Threshold", "0"))));

    assertThat(thrown).hasMessageThat().contains("LawOfDemeter:Threshold (0) must be >= 1");
  }

  @Test
  public void matchesGlob() {
    assertThat(LawOfDemeterDepthCalculator.matchesGlob("RequestBuilder", "*Builder")).isTrue();
    assertThat(LawOfDemeterDepthCalculator.matchesGlob("AbstractRequest", "Abstract*")).isTrue();
    assertThat(LawOfDemeterDepthCalculator.matchesGlob("MyRequestBuilder", "*Request*")).isTrue();
    assertThat(LawOfDemeterDepthCalculator.matchesGlob("RequestBuilder", "Response*")).isFalse();
  }
}
