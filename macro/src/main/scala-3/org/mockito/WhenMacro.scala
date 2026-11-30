package org.mockito

import org.mockito.Utils.*
import org.mockito.WhenMacroRuntime.{ AnswerActions, AnswerPFActions, RealMethod }
import org.mockito.stubbing.{ OngoingStubbing, ScalaFirstStubbing, ScalaOngoingStubbing }
import org.scalactic.Prettifier

import scala.collection.mutable
import scala.quoted.*

/**
 * Scala 3 macro implementations for the idiomatic when/stubbing DSL.
 *
 * High-level flow:
 *   1. Parse the stubbed invocation syntax tree.
 *   2. Rewrite args so raw literals are wrapped consistently while matcher args are preserved.
 *   3. Emit regular Mockito runtime calls (`Mockito.when`, stubbing wrappers), so runtime behavior stays in shared code.
 *
 * Runtime support classes are in [[WhenMacroRuntime]].
 */
object WhenMacro {
  // Re-export runtime classes for backward compatibility
  type AnswerActions[T]   = WhenMacroRuntime.AnswerActions[T]
  type AnswerPFActions[T] = WhenMacroRuntime.AnswerPFActions[T]
  val RealMethod = WhenMacroRuntime.RealMethod

  // Raw macro: transforms arguments and wraps in Mockito.when, returns OngoingStubbing[T]
  // Used by cats/scalaz modules to build their own action wrappers
  inline def whenRaw[T](inline stubbing: T): OngoingStubbing[T] =
    ${ whenRawMacro[T]('stubbing) }

  def whenRawMacro[T: Type](stubbing: Expr[T])(using Quotes): Expr[OngoingStubbing[T]] = {
    val transformed = doTransformInvocation(stubbing)
    '{ org.mockito.Mockito.when[T]($transformed) }
  }

  // Macro methods for IdiomaticStubbing extension methods (return action objects)
  inline def shouldReturn[T](inline stubbing: T): Any =
    ${ shouldReturnMacro[T]('stubbing) }

  def shouldReturnMacro[T: Type](stubbing: Expr[T])(using Quotes): Expr[Any] = {
    import quotes.reflect.*
    buildActionWrapper[T]("org.mockito.IdiomaticMockitoBaseRuntime.ReturnActions", buildScalaFirstStubbing[T](stubbing))
  }

  /**
   * Value-aware stubbing used by `shouldReturn`/`mustReturn`/`returns`.
   *
   * Taking the returned value(s) as a separate type parameter `V` (rather than unifying with the stubbed type `T`) lets this macro decide, by inspecting the two types, how to
   * build the stubbing:
   *   - `V` conforms to `T` (normal/sub-typed value): stub at `T`.
   *   - `V` numerically widens to `T` (e.g. `Long` method stubbed with an `Int`): stub at `T`, coercing the value with `toLong`/`toDouble`/... so the runtime value has the
   *     method's return type instead of being boxed as the narrower type.
   *   - `T` is a polymorphic type whose parameter defaulted (e.g. `Either[String, Resp[Any]]`) while `V` is more specific: stub at `V`, so the value's type drives inference.
   *   - an implicit conversion from `V` to `T` (`Conversion[V, T]` or `V => T`) is in scope: stub at `T`, applying the conversion to each returned value.
   *   - otherwise the stub is a genuine type error and is rejected with a clear message.
   */
  transparent inline def returnsValue[T, V](inline stubbing: T, inline value: V, inline values: V*): ScalaOngoingStubbing[?] =
    ${ returnsValueMacro[T, V]('stubbing, 'value, 'values) }

  // Scala weak conformance is not a linear order: the main chain is Byte < Short < Int < Long < Float <
  // Double, while Char widens directly to Int (and wider) but is unrelated to Byte/Short. Each key maps
  // to the set of types it may widen to, so e.g. Byte -> Char is correctly *not* a widening.
  private val numericWidening: Map[String, Set[String]] = {
    val chain   = List("scala.Byte", "scala.Short", "scala.Int", "scala.Long", "scala.Float", "scala.Double")
    val onChain = chain.tails.collect { case from :: wider => from -> wider.toSet }.toMap
    onChain + ("scala.Char" -> Set("scala.Int", "scala.Long", "scala.Float", "scala.Double"))
  }

  def returnsValueMacro[T: Type, V: Type](stubbing: Expr[T], value: Expr[V], values: Expr[Seq[V]])(using Quotes): Expr[ScalaOngoingStubbing[?]] = {
    import quotes.reflect.*
    val transformed = doTransformInvocation(stubbing)

    def stripSyntheticTyped(t: Term): Term = t match {
      case Inlined(call, bindings, body) => Inlined(call, bindings, stripSyntheticTyped(body))
      case Typed(inner, _: Inferred)     => stripSyntheticTyped(inner)
      case other                         => other
    }

    @annotation.tailrec
    def rawTerm(t: Term): Term = t match {
      case Inlined(_, _, body)       => rawTerm(body)
      case Typed(inner, _: Inferred) => rawTerm(inner)
      case other                     => other
    }

    def typeParamVariances(tycon: TypeRepr, arity: Int): List[Int] = {
      val tparams = tycon.typeSymbol.declaredTypes.filter(_.isTypeParam)
      if (tparams.length == arity)
        tparams.map { tp =>
          if (tp.flags.is(Flags.Covariant)) 1
          else if (tp.flags.is(Flags.Contravariant)) -1
          else 0
        }
      else List.fill(arity)(0)
    }

    // Treats `Any`/`Nothing` positions in the target `t` as wildcards, so a polymorphic method whose
    // type parameter defaulted to `Any` accepts a more specific value, while respecting type parameter
    // variance so concrete invariant targets (e.g. `Set[String]` vs `Set[Nothing]`) do not trigger
    // downcast stubbing.
    def compatible(t: TypeRepr, v: TypeRepr): Boolean = {
      def sameTyconCompatible(t1: TypeRepr, v1: TypeRepr, variance: Int): Boolean =
        if (variance == 1) compatible(t1, v1)
        else if (variance == -1) (t1 <:< v1) || (t1 =:= TypeRepr.of[Any]) || (t1 =:= TypeRepr.of[Nothing])
        else (t1 =:= v1) || (t1 =:= TypeRepr.of[Any]) || (t1 =:= TypeRepr.of[Nothing]) || sameStructure(t1, v1)

      def sameStructure(t1: TypeRepr, v1: TypeRepr): Boolean =
        (t1.dealias, v1.dealias) match {
          case (AppliedType(c1, a1), AppliedType(c2, a2)) if c1 =:= c2 && a1.length == a2.length =>
            a1.lazyZip(a2).lazyZip(typeParamVariances(c1, a1.length)).forall((x, y, variance) => sameTyconCompatible(x, y, variance))
          case _ => false
        }

      (v <:< t) || (t =:= TypeRepr.of[Any]) || (t =:= TypeRepr.of[Nothing]) || sameStructure(t, v)
    }

    // Use the actual stubbing expression's type if the caller matched a wider overload
    // (e.g. `Set[String]` / `Seq[String]` / `Map[K, V]` matching the `I => O` / `PartialFunction[I, O]` overload).
    val paramT       = TypeRepr.of[T].widen.dealias
    val actualStubT  = rawTerm(stubbing.asTerm).tpe.widen.dealias
    val tT           = if (actualStubT <:< paramT) actualStubT else paramT
    val paramV       = TypeRepr.of[V].widen.dealias
    val actualFirstV = rawTerm(value.asTerm).tpe.widen.dealias
    val tV           =
      if (actualStubT <:< paramT && !(paramT <:< actualStubT)) {
        val restArgTypes = Varargs.unapply(values).getOrElse(Nil).toList.map(e => rawTerm(e.asTerm).tpe.widen.dealias)
        (actualFirstV :: restArgTypes).find(t => !(t <:< tT) && compatible(tT, t)).getOrElse(actualFirstV)
      } else paramV

    def inTargetRange(n: Int): Boolean = tT.typeSymbol.fullName match {
      case "scala.Byte"  => n >= Byte.MinValue && n <= Byte.MaxValue
      case "scala.Short" => n >= Short.MinValue && n <= Short.MaxValue
      case "scala.Char"  => n >= Char.MinValue && n <= Char.MaxValue
      case _             => false
    }

    def isDefaultedTypeArg(tpt: TypeTree): Boolean = {
      val synthetic = tpt match {
        case _: Inferred => true
        case _           => tpt.pos.start == tpt.pos.end
      }
      val raw = tpt.tpe
      val t   = raw.dealias
      synthetic && (
        (t =:= TypeRepr.of[Any]) ||
          (t =:= TypeRepr.of[Nothing]) ||
          (t =:= TypeRepr.of[Object]) ||
          (t =:= TypeRepr.of[Null]) ||
          raw.typeSymbol.name == "<FromJavaObject>"
      )
    }

    def substitutePolyParams(t: TypeRepr, poly: PolyType, args: List[TypeRepr]): TypeRepr = t match {
      case pr: ParamRef if pr.binder == poly => args(pr.paramNum)
      case AppliedType(tycon, targs)         => substitutePolyParams(tycon, poly, args).appliedTo(targs.map(substitutePolyParams(_, poly, args)))
      case AndType(left, right)              => AndType(substitutePolyParams(left, poly, args), substitutePolyParams(right, poly, args))
      case OrType(left, right)               => OrType(substitutePolyParams(left, poly, args), substitutePolyParams(right, poly, args))
      case TypeBounds(lo, hi)                => TypeBounds(substitutePolyParams(lo, poly, args), substitutePolyParams(hi, poly, args))
      case ByNameType(underlying)            => ByNameType(substitutePolyParams(underlying, poly, args))
      case AnnotatedType(underlying, annot)  => AnnotatedType(substitutePolyParams(underlying, poly, args), annot)
      case other                             => other
    }

    def mentionsPoly(t: TypeRepr, poly: PolyType): Boolean = t match {
      case pr: ParamRef if pr.binder == poly => true
      case AppliedType(tycon, targs)         => mentionsPoly(tycon, poly) || targs.exists(mentionsPoly(_, poly))
      case AndType(left, right)              => mentionsPoly(left, poly) || mentionsPoly(right, poly)
      case OrType(left, right)               => mentionsPoly(left, poly) || mentionsPoly(right, poly)
      case TypeBounds(lo, hi)                => mentionsPoly(lo, poly) || mentionsPoly(hi, poly)
      case ByNameType(underlying)            => mentionsPoly(underlying, poly)
      case AnnotatedType(underlying, _)      => mentionsPoly(underlying, poly)
      case _                                 => false
    }

    def unifyPolyReturn(
        pattern: TypeRepr,
        target: TypeRepr,
        poly: PolyType,
        fixed: Map[Int, TypeRepr]
    ): Option[Map[Int, TypeRepr]] = {
      val solved = mutable.Map.empty[Int, TypeRepr]

      def checkGround(t1: TypeRepr, t2: TypeRepr, variance: Int): Boolean =
        if (variance == 1) t1 <:< t2
        else if (variance == -1) t2 <:< t1
        else t1 =:= t2

      def unify(patRaw: TypeRepr, tgtRaw: TypeRepr, variance: Int): Boolean = {
        val pat = patRaw.dealias
        val tgt = tgtRaw.dealias
        (pat, tgt) match {
          case (AnnotatedType(pUnder, _), _)          => unify(pUnder, tgt, variance)
          case (_, AnnotatedType(tUnder, _))          => unify(pat, tUnder, variance)
          case (pr: ParamRef, _) if pr.binder == poly =>
            val idx = pr.paramNum
            fixed.get(idx) match {
              case Some(fixedTpe) => checkGround(fixedTpe, tgt, variance)
              case None           =>
                solved.get(idx) match {
                  case None =>
                    solved(idx) = tgt
                    true
                  case Some(prev) if prev =:= tgt =>
                    true
                  case Some(prev) if variance == 1 =>
                    if (tgt <:< prev) { solved(idx) = tgt; true }
                    else prev <:< tgt
                  case Some(prev) if variance == -1 =>
                    if (prev <:< tgt) { solved(idx) = tgt; true }
                    else tgt <:< prev
                  case Some(_) =>
                    false
                }
            }
          case _ if !mentionsPoly(pat, poly) =>
            checkGround(pat, tgt, variance)
          case (AppliedType(pCon, pArgs), AppliedType(tCon, tArgs)) if pCon =:= tCon && pArgs.length == tArgs.length =>
            pArgs.lazyZip(tArgs).lazyZip(typeParamVariances(pCon, pArgs.length)).forall { (pArg, tArg, childVar) =>
              val combinedVar = if (variance == 0 || childVar == 0) 0 else variance * childVar
              unify(pArg, tArg, combinedVar)
            }
          case (AppliedType(_, _), AppliedType(tCon, tArgs)) if variance == 1 && pat.derivesFrom(tCon.typeSymbol) =>
            pat.baseType(tCon.typeSymbol).dealias match {
              case AppliedType(bCon, bArgs) if bCon =:= tCon && bArgs.length == tArgs.length =>
                bArgs.lazyZip(tArgs).lazyZip(typeParamVariances(tCon, tArgs.length)).forall { (bArg, tArg, childVar) =>
                  val combinedVar = if (childVar == 0) 0 else childVar
                  unify(bArg, tArg, combinedVar)
                }
              case _ => false
            }
          case _ =>
            false
        }
      }

      if (unify(pattern, target, variance = 1)) Some((fixed ++ solved).toMap) else None
    }

    def repeatedElemType(tpe: TypeRepr): Option[TypeRepr] = tpe.dealias match {
      case AnnotatedType(AppliedType(con, List(elem)), annot)
          if annot.tpe.typeSymbol.fullName == "scala.annotation.internal.Repeated" || con.typeSymbol == defn.RepeatedParamClass =>
        Some(elem)
      case AppliedType(con, List(elem)) if con.typeSymbol == defn.RepeatedParamClass =>
        Some(elem)
      case _ => None
    }

    def retypeDefaultedPolyCall(argTerm: Term, target: TypeRepr): Option[Term] = {
      def peelOuter(t: Term): (Term, Term => Term) = t match {
        case Inlined(call, bindings, body) =>
          val (inner, wrap) = peelOuter(body)
          (inner, x => Inlined(call, bindings, wrap(x)))
        case Block(stats, expr) =>
          val (inner, wrap) = peelOuter(expr)
          (inner, x => Block(stats, wrap(x)))
        case other => (other, identity)
      }

      @annotation.tailrec
      def peelApplies(t: Term, acc: List[Apply] = Nil): Option[(TypeApply, List[Apply])] = t match {
        case a @ Apply(fn, _) => peelApplies(fn, a :: acc)
        case ta: TypeApply    => Some((ta, acc))
        case _                => None
      }

      @annotation.tailrec
      def peelMethodResult(t: TypeRepr, remainingApplies: Int): Option[TypeRepr] =
        if (remainingApplies == 0) Some(t.widenByName)
        else
          t.dealias match {
            case mt: MethodType => peelMethodResult(mt.resType, remainingApplies - 1)
            case _              => None
          }

      def checkAndRebuildApplies(
          curType: TypeRepr,
          remainingApplies: List[Apply],
          poly: PolyType,
          solvedTypes: List[TypeRepr],
          accArgs: List[List[Term]]
      ): Option[(TypeRepr, List[List[Term]])] = remainingApplies match {
        case Nil =>
          Some((curType.widenByName, accArgs.reverse))
        case origApply :: restApplies =>
          curType.dealias match {
            case mt: MethodType if mt.paramTypes.length == origApply.args.length =>
              val expectedParamTypes             = mt.paramTypes.map(substitutePolyParams(_, poly, solvedTypes))
              val newArgsOpt: Option[List[Term]] =
                if (mt.isImplicit) {
                  val searched = expectedParamTypes.map { pt =>
                    Implicits.search(pt) match {
                      case iss: ImplicitSearchSuccess => Some(iss.tree)
                      case _                          => None
                    }
                  }
                  if (searched.forall(_.isDefined)) Some(searched.flatten) else None
                } else {
                  val rebuilt = origApply.args.zip(expectedParamTypes).map { case (arg, expected) =>
                    (arg, repeatedElemType(expected)) match {
                      case (Typed(Repeated(elems, _), _), Some(elemType)) if elems.forall(_.tpe <:< elemType) =>
                        Some(Typed(Repeated(elems, Inferred(elemType)), Inferred(expected)))
                      case _ if arg.tpe <:< expected =>
                        Some(arg)
                      case _ =>
                        None
                    }
                  }
                  if (rebuilt.forall(_.isDefined)) Some(rebuilt.flatten) else None
                }
              newArgsOpt.flatMap { newArgs =>
                checkAndRebuildApplies(mt.resType, restApplies, poly, solvedTypes, newArgs :: accArgs)
              }
            case _ => None
          }
      }

      val (coreTerm, wrapOuter) = peelOuter(argTerm)
      peelApplies(coreTerm).flatMap { case (ta @ TypeApply(fun, targs), applies) =>
        val defaultedIndices = targs.zipWithIndex.collect { case (tpt, i) if isDefaultedTypeArg(tpt) => i }.toSet
        if (defaultedIndices.isEmpty) None
        else
          fun.tpe.widen.dealias match {
            case poly: PolyType if poly.paramBounds.length == targs.length =>
              val fixed = targs.zipWithIndex.collect { case (tpt, i) if !defaultedIndices.contains(i) => i -> tpt.tpe }.toMap
              peelMethodResult(poly.resType, applies.length).flatMap { retPattern =>
                unifyPolyReturn(retPattern, target, poly, fixed).flatMap { bindings =>
                  if (!defaultedIndices.exists(bindings.contains)) None
                  else {
                    val solvedTypes = (0 until targs.length).toList.map(i => bindings.getOrElse(i, targs(i).tpe))
                    val boundsOk    = poly.paramBounds.zip(solvedTypes).forall { case (tb, arg) =>
                      substitutePolyParams(tb, poly, solvedTypes) match {
                        case TypeBounds(lo, hi) =>
                          val effectiveHi = if (hi.typeSymbol.name == "<FromJavaObject>") TypeRepr.of[Any] else hi
                          (lo <:< arg) && (arg <:< effectiveHi)
                        case _ => false
                      }
                    }
                    if (!boundsOk) None
                    else
                      checkAndRebuildApplies(poly.resType, applies, poly, solvedTypes, Nil).flatMap { case (resType, newArgsLists) =>
                        val finalRes = substitutePolyParams(resType, poly, solvedTypes).widen.dealias
                        if (!(finalRes <:< target)) None
                        else {
                          val newTa   = TypeApply.copy(ta)(fun, solvedTypes.map(Inferred(_)))
                          val applied = applies.zip(newArgsLists).foldLeft[Term](newTa) { case (fn, (origApply, newArgs)) =>
                            Apply.copy(origApply)(fn, newArgs)
                          }
                          val rebuilt = wrapOuter(applied)
                          if (rebuilt.tpe.widen.dealias <:< target) Some(rebuilt) else None
                        }
                      }
                  }
                }
              }
            case _ => None
          }
      }
    }

    val boxed: Map[String, TypeRepr] = Map(
      "scala.Byte"    -> TypeRepr.of[java.lang.Byte],
      "scala.Short"   -> TypeRepr.of[java.lang.Short],
      "scala.Char"    -> TypeRepr.of[java.lang.Character],
      "scala.Int"     -> TypeRepr.of[java.lang.Integer],
      "scala.Long"    -> TypeRepr.of[java.lang.Long],
      "scala.Float"   -> TypeRepr.of[java.lang.Float],
      "scala.Double"  -> TypeRepr.of[java.lang.Double],
      "scala.Boolean" -> TypeRepr.of[java.lang.Boolean]
    )

    // `Int` stubbed on a method returning e.g. `java.lang.Long` (typically Java interop): a Scala numeric
    // that weakly conforms to the target's primitive is widened and boxed, matching the Scala 2 DSL.
    def boxWidenPrim(argWiden: TypeRepr): Option[String] = {
      val widenTargets = argWiden.typeSymbol.fullName :: numericWidening.getOrElse(argWiden.typeSymbol.fullName, Set.empty).toList
      widenTargets.find(p => boxed.get(p).exists(_ <:< tT))
    }

    def isRepeatedOrSynthetic(tpt: TypeTree): Boolean = tpt match {
      case _: Inferred => true
      case _           => tpt.tpe.typeSymbol == defn.RepeatedParamClass
    }

    def stripRepeatedAndSynthetic(t: Term): Term = t match {
      case Inlined(call, bindings, body)                   => Inlined(call, bindings, stripRepeatedAndSynthetic(body))
      case Typed(inner, tpt) if isRepeatedOrSynthetic(tpt) => stripRepeatedAndSynthetic(inner)
      case other                                           => other
    }

    // Fallback matching Scala 2's ReturnActions[T].apply(value: T): look up an implicit conversion
    // in caller scope for this argument (`Conversion[From, To]` / `implicit def`, or `From => To`).
    // Only `NoMatchingImplicits` falls back to `Function1` (and only when neither exists does `Any`
    // fall back to the legacy runtime cast); ambiguity or divergence is reported directly.
    def applyImplicitConversionOrFallback[tgt: Type](argTerm: Term, fromType: TypeRepr, argWiden: TypeRepr, pos: Position): Expr[tgt] =
      fromType.asType match {
        case '[src] =>
          val convOpt: Option[Term] = Implicits.search(TypeRepr.of[Conversion[src, tgt]]) match {
            case iss: ImplicitSearchSuccess => Some(iss.tree)
            case _: NoMatchingImplicits     =>
              Implicits.search(TypeRepr.of[src => tgt]) match {
                case iss: ImplicitSearchSuccess => Some(iss.tree)
                case _: NoMatchingImplicits     => None
                case err: ImplicitSearchFailure => report.errorAndAbort(err.explanation, pos)
              }
            case err: ImplicitSearchFailure => report.errorAndAbort(err.explanation, pos)
          }
          convOpt match {
            case Some(conv) =>
              if (conv.tpe <:< TypeRepr.of[src => tgt]) '{ ${ conv.asExprOf[src => tgt] }(${ argTerm.asExprOf[src] }) } else Apply(conv, List(argTerm)).asExprOf[tgt]
            case None if argWiden =:= TypeRepr.of[Any] =>
              '{ ${ argTerm.asExpr }.asInstanceOf[tgt] }
            case None =>
              report.errorAndAbort(s"Cannot stub a method returning ${tT.show} with a value of type ${argWiden.show}", pos)
          }
      }

    val castStubbing = !(tV <:< tT) && compatible(tT, tV)
    val targetType   = if (castStubbing) tV else tT

    // A single quote is emitted per expansion (rather than unifying several `if`/`else` branches),
    // so `transparent inline` can refine the result to the precise `ScalaOngoingStubbing[targetType]`.
    targetType.asType match {
      case '[tgt] =>
        // Numeric literal narrowing (per the spec, mirrored by plain Scala assignment and the Scala 2 DSL):
        // an `Int` *constant* whose value is in the target's range may narrow to Byte/Short/Char.
        def coerceArg(argTerm: Term, argType: TypeRepr, allowLiteralNarrow: Boolean, pos: Position): Expr[tgt] = {
          val argWiden      = argType.widen.dealias
          val numericWiden  = numericWidening.get(argWiden.typeSymbol.fullName).exists(_.contains(tT.typeSymbol.fullName))
          val literalNarrow = allowLiteralNarrow && (argWiden =:= TypeRepr.of[Int]) && argTerm.asExprOf[Int].value.exists(inTargetRange)
          if (argWiden <:< targetType) argTerm.asExprOf[tgt]
          else if (numericWiden || literalNarrow) Select.unique(argTerm, "to" + tT.typeSymbol.name).asExprOf[tgt]
          else
            boxWidenPrim(argWiden) match {
              case Some(prim) =>
                val widened: Expr[Any] =
                  if (prim == argWiden.typeSymbol.fullName) argTerm.asExprOf[Any]
                  else Select.unique(argTerm, "to" + prim.stripPrefix("scala.")).asExprOf[Any]
                '{ $widened.asInstanceOf[tgt] }
              case None =>
                retypeDefaultedPolyCall(argTerm, targetType) match {
                  case Some(retyped) => retyped.asExprOf[tgt]
                  case None          => applyImplicitConversionOrFallback[tgt](argTerm, argType, argWiden, pos)
                }
            }
        }

        def coerceExpr(e: Expr[?]): Expr[tgt] = {
          val clean = stripSyntheticTyped(e.asTerm)
          val raw   = rawTerm(clean)
          coerceArg(clean, raw.tpe.widen, allowLiteralNarrow = true, raw.pos)
        }

        val whenArg: Expr[tgt]   = if (castStubbing) '{ $transformed.asInstanceOf[tgt] } else transformed.asExprOf[tgt]
        val first: Expr[tgt]     = coerceExpr(value)
        val rest: Expr[Seq[tgt]] = Varargs.unapply(values) match {
          case Some(varargExprs) =>
            Varargs(varargExprs.map(coerceExpr))
          case None if tV <:< targetType =>
            values.asExprOf[Seq[tgt]]
          case None =>
            val spliced = stripRepeatedAndSynthetic(values.asTerm)
            if (spliced.tpe <:< TypeRepr.of[Seq[tgt]])
              spliced.asExprOf[Seq[tgt]]
            else if (spliced.tpe <:< TypeRepr.of[scala.collection.Seq[tgt]])
              '{ ${ spliced.asExprOf[scala.collection.Seq[tgt]] }.toSeq }
            else {
              val rawSpliced = rawTerm(spliced)
              report.errorAndAbort(
                s"Cannot stub a method returning ${tT.show} with spliced values of type ${rawSpliced.tpe.widen.dealias.show}",
                rawSpliced.pos
              )
            }
        }
        '{ new ScalaFirstStubbing[tgt](org.mockito.Mockito.when[tgt]($whenArg)).thenReturn($first, $rest*) }
    }
  }

  inline def shouldThrow[T](inline stubbing: T): Any =
    ${ shouldThrowMacro[T]('stubbing) }

  def shouldThrowMacro[T: Type](stubbing: Expr[T])(using Quotes): Expr[Any] = {
    import quotes.reflect.*
    buildActionWrapper[T]("org.mockito.IdiomaticMockitoBaseRuntime.ThrowActions", buildScalaFirstStubbing[T](stubbing))
  }

  inline def shouldAnswer[T](inline stubbing: T): Any =
    ${ shouldAnswerMacro[T]('stubbing) }

  def shouldAnswerMacro[T: Type](stubbing: Expr[T])(using Quotes): Expr[Any] = {
    import quotes.reflect.*
    buildActionWrapper[T]("org.mockito.WhenMacroRuntime.AnswerActions", buildScalaFirstStubbing[T](stubbing))
  }

  inline def shouldAnswerPF[T](inline stubbing: T): Any =
    ${ shouldAnswerPFMacro[T]('stubbing) }

  def shouldAnswerPFMacro[T: Type](stubbing: Expr[T])(using Quotes): Expr[Any] = {
    import quotes.reflect.*
    buildActionWrapper[T]("org.mockito.WhenMacroRuntime.AnswerPFActions", buildScalaFirstStubbing[T](stubbing))
  }

  inline def isLenient[T](inline stubbing: => T)(using pt: Prettifier): ScalaFirstStubbing[T] =
    ${ isLenientImpl[T]('stubbing, 'pt) }

  def isLenientImpl[T: Type](
      stubbing: Expr[T],
      pt: Expr[Prettifier]
  )(using Quotes): Expr[ScalaFirstStubbing[T]] = {
    val transformed = doTransformInvocation(stubbing)
    '{
      val s = new ScalaFirstStubbing[T](org.mockito.Mockito.when[T]($transformed))
      s.isLenient()
      s
    }
  }

  inline def shouldCallRealMethod[T](inline stubbing: => T)(using pt: Prettifier): ScalaOngoingStubbing[T] =
    ${ shouldCallRealMethodImpl[T]('stubbing, 'pt) }

  def shouldCallRealMethodImpl[T: Type](
      stubbing: Expr[T],
      pt: Expr[Prettifier]
  )(using Quotes): Expr[ScalaOngoingStubbing[T]] = {
    val transformed = doTransformInvocation(stubbing)
    '{ new ScalaOngoingStubbing[T](org.mockito.Mockito.when[T]($transformed).thenCallRealMethod()) }
  }

  /**
   * Transform a method invocation by wrapping non-matcher arguments in DefaultMatcher
   */
  private def transformInvocation(using
      Quotes
  )(
      invocation: quotes.reflect.Term,
      hoisted: mutable.ListBuffer[quotes.reflect.Statement],
      matcherValNames: Set[String] = Set.empty
  ): quotes.reflect.Term = {
    import quotes.reflect.*

    invocation match {
      // Handle inlined expressions (from Scala 3 inline expansion)
      case Inlined(call, bindings, expansion) =>
        Inlined(call, bindings, transformInvocation(expansion, hoisted, matcherValNames))

      // Handle blocks with hoisted named args (Scala 3 desugars named args into val defs)
      case Block(stats, expr) =>
        transformBlock(stats, expr, matcherValNames)(transformInvocation(_, hoisted, _))

      // Match: obj.method[TypeArgs](args1)(args2)...
      case Apply(fun, args) =>
        val transformedArgs = transformArgsForApply(fun, args, hoisted, matcherValNames)
        Apply(transformInvocation(fun, hoisted, matcherValNames), transformedArgs)

      // Match: obj.method[TypeArgs]
      case TypeApply(fun, targs) =>
        TypeApply(transformInvocation(fun, hoisted, matcherValNames), targs)

      // Match: obj.method (no args, no type args) or base case
      case _ => invocation
    }
  }

  private def doTransformInvocation[T: Type](using Quotes)(stubbing: Expr[T]): Expr[T] = {
    import quotes.reflect.*
    val hoisted     = mutable.ListBuffer.empty[Statement]
    val transformed = transformInvocation(stubbing.asTerm, hoisted)
    (if (hoisted.nonEmpty) Block(hoisted.toList, transformed) else transformed).asExprOf[T]
  }

  /**
   * Build: new ScalaFirstStubbing[T](Mockito.when[T](transformed)) Shared by shouldReturnMacro/shouldThrowMacro/shouldAnswerMacro/shouldAnswerPFMacro.
   */
  private def buildScalaFirstStubbing[T: Type](using Quotes)(stubbing: Expr[T]): quotes.reflect.Term = {
    import quotes.reflect.*
    val transformed             = doTransformInvocation(stubbing).asTerm
    val scalaFirstStubbingClass = Symbol.requiredClass("org.mockito.stubbing.ScalaFirstStubbing")
    val mockitoClass            = Symbol.requiredModule("org.mockito.Mockito")
    val whenCall                = TypeApply(Select.unique(Ref(mockitoClass), "when"), List(TypeTree.of[T])).appliedTo(transformed)
    TypeApply(
      Select(New(TypeTree.ref(scalaFirstStubbingClass)), scalaFirstStubbingClass.primaryConstructor),
      List(TypeTree.of[T])
    ).appliedTo(whenCall)
  }

  /**
   * Build: new ActionClass[T](scalaStubbing).asExprOf[Any] actionClassName is a fully-qualified class name, e.g. "org.mockito.IdiomaticMockitoBaseRuntime.ReturnActions"
   */
  private def buildActionWrapper[T: Type](using Quotes)(actionClassName: String, scalaStubbing: quotes.reflect.Term): Expr[Any] = {
    import quotes.reflect.*
    val actionClass = Symbol.requiredClass(actionClassName)
    TypeApply(
      Select(New(TypeTree.ref(actionClass)), actionClass.primaryConstructor),
      List(TypeTree.of[T])
    ).appliedTo(scalaStubbing).asExprOf[Any]
  }
}
