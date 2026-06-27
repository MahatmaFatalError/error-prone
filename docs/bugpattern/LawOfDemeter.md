The Law of Demeter encourages code to talk only to direct collaborators instead
of reaching through nested object graphs. This check reports method calls on
objects reached through another object.

For example:

```java
class Test {
  void process(Order order) {
    order.getCustomer().getName(); // flagged
  }
}
```

The check also tracks straightforward local assignments, so splitting the chain
across a local variable is still reported:

```java
class Test {
  void process(Order order) {
    Customer customer = order.getCustomer();
    customer.getName(); // flagged
  }
}
```

Direct calls on parameters, fields, local variables, `this`, `super`, and newly
constructed objects are allowed:

```java
class Test {
  void process(Order order) {
    order.validate(); // allowed
    new StringBuilder().append("value"); // allowed
  }
}
```

The check is conservative around common fluent APIs. Builder-like and fluent
same-type-returning calls are ignored, and stream-like or optional-like wrapper
types are treated as transparent:

```java
class Test {
  void process(Builder builder, List<String> values) {
    builder.setName("name").setEnabled(true).build(); // allowed
    values.stream().filter(value -> !value.isEmpty()).count(); // allowed
  }
}
```

## Configuration

The default threshold is `1`. A higher threshold allows shallower chains:

```shell
-XepOpt:LawOfDemeter:Threshold=2
```

The exemption lists can be replaced with check-specific flags:

```shell
-XepOpt:LawOfDemeter:ExemptClassPatterns=*Builder,*Fluent
-XepOpt:LawOfDemeter:ExemptAnnotations=com.google.auto.value.AutoValue.Builder
-XepOpt:LawOfDemeter:ExemptTransparentTypes=java.util.stream.Stream,java.util.Optional
-XepOpt:LawOfDemeter:ExemptValueTypes=java.time.Instant,java.math.BigDecimal
```

Each exemption flag replaces the built-in defaults rather than merging with
them. Include the default values explicitly if you want to extend rather than
replace them.

## Limitations

This check intentionally uses a narrow analysis to avoid broad architectural
guessing:

* It tracks straight-line local variable assignments only.
* It does not compute precise branch joins or loop fixpoints.
* Field-access chains are not counted as additional method-call hops.
* Same-type-returning methods are treated as fluent, even when they are not
  builders.

Because this is an architecture rule with codebase-specific tradeoffs, it is
disabled by default and intended for projects that explicitly opt in.
