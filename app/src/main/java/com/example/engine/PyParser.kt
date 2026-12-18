package com.example.engine

/**
 * Python 3 Lexer, AST, and Recursive-Descent Parser.
 * Supports multi-line triple-quoted strings, f-strings, type annotations,
 * lambdas, comprehensions, slicing, decorators, with-blocks, and try/except/finally.
 */
object PySyntax {

  enum class TokType { IDENT, NUMBER, STRING, FSTRING, OP, NEWLINE, INDENT, DEDENT, EOF }

  data class Token(val type: TokType, val text: String, val line: Int)

  sealed interface Stmt {
    val line: Int
  }

  data class ExprStmt(val expr: Expr, override val line: Int) : Stmt
  data class AssignStmt(val target: Expr, val op: String, val value: Expr, override val line: Int) : Stmt
  data class IfStmt(val branches: List<Pair<Expr, List<Stmt>>>, val elseBody: List<Stmt>, override val line: Int) : Stmt
  data class WhileStmt(val cond: Expr, val body: List<Stmt>, val elseBody: List<Stmt>, override val line: Int) : Stmt
  data class ForStmt(val targets: List<String>, val iter: Expr, val body: List<Stmt>, val elseBody: List<Stmt>, override val line: Int) : Stmt
  data class DefStmt(
    val name: String,
    val params: List<ParamSpec>,
    val body: List<Stmt>,
    val decorators: List<String> = emptyList(),
    override val line: Int,
  ) : Stmt
  data class ClassStmt(
    val name: String,
    val bases: List<Expr>,
    val body: List<Stmt>,
    val decorators: List<String> = emptyList(),
    override val line: Int,
  ) : Stmt
  data class ReturnStmt(val value: Expr?, override val line: Int) : Stmt
  data class ImportStmt(val module: String, val alias: String?, val names: List<Pair<String, String>>, override val line: Int) : Stmt
  data class WithStmt(val items: List<Pair<Expr, String?>>, val body: List<Stmt>, override val line: Int) : Stmt
  data class TryStmt(
    val tryBody: List<Stmt>,
    val exceptClauses: List<Pair<String?, List<Stmt>>>,
    val elseBody: List<Stmt>,
    val finallyBody: List<Stmt>,
    override val line: Int,
  ) : Stmt
  data class RaiseStmt(val expr: Expr?, override val line: Int) : Stmt
  data class AssertStmt(val cond: Expr, val msg: Expr?, override val line: Int) : Stmt
  data class DelStmt(val target: Expr, override val line: Int) : Stmt
  data class BreakStmt(override val line: Int) : Stmt
  data class ContinueStmt(override val line: Int) : Stmt
  data class PassStmt(override val line: Int) : Stmt

  data class ParamSpec(
    val name: String,
    val defaultExpr: Expr?,
    val isVarArg: Boolean = false,
    val isKwArg: Boolean = false,
  )

  sealed interface Expr
  data class LitExpr(val value: Any?) : Expr
  data class FStringExpr(val template: String) : Expr
  data class VarExpr(val name: String) : Expr
  data class ListExpr(val items: List<Expr>, val isTuple: Boolean = false) : Expr
  data class SetExpr(val items: List<Expr>) : Expr
  data class DictExpr(val entries: List<Pair<Expr, Expr>>) : Expr
  data class ListCompExpr(val elem: Expr, val targets: List<String>, val iter: Expr, val cond: Expr?) : Expr
  data class DictCompExpr(val key: Expr, val value: Expr, val targets: List<String>, val iter: Expr, val cond: Expr?) : Expr
  data class AttrExpr(val obj: Expr, val attr: String) : Expr
  data class IndexExpr(val obj: Expr, val index: Expr) : Expr
  data class SliceExpr(val obj: Expr, val start: Expr?, val stop: Expr?, val step: Expr?) : Expr
  data class CallExpr(val fn: Expr, val args: List<CallArg>) : Expr
  data class CallArg(val name: String?, val expr: Expr, val isStar: Boolean = false, val isDoubleStar: Boolean = false)
  data class UnaryExpr(val op: String, val expr: Expr) : Expr
  data class BinExpr(val left: Expr, val op: String, val right: Expr) : Expr
  data class TernaryExpr(val trueExpr: Expr, val cond: Expr, val falseExpr: Expr) : Expr
  data class LambdaExpr(val params: List<ParamSpec>, val body: Expr) : Expr

  class Lexer(rawSource: String) {
    private val src = rawSource.replace("\r\n", "\n").replace("\r", "\n")
    private var pos = 0
    private var line = 1

    fun tokenize(): List<Token> {
      val tokens = mutableListOf<Token>()
      val indents = ArrayDeque<Int>().apply { addLast(0) }
      var parenDepth = 0
      var atLineStart = true

      while (pos < src.length) {
        if (atLineStart && parenDepth == 0) {
          var indent = 0
          var scan = pos
          while (scan < src.length && (src[scan] == ' ' || src[scan] == '\t')) {
            indent += if (src[scan] == '\t') 4 else 1
            scan++
          }
          // Skip blank or comment-only lines without emitting INDENT/DEDENT
          if (scan >= src.length || src[scan] == '\n' || src[scan] == '#') {
            pos = scan
            if (pos < src.length && src[pos] == '#') {
              while (pos < src.length && src[pos] != '\n') pos++
            }
            if (pos < src.length && src[pos] == '\n') {
              pos++
              line++
            }
            continue
          }
          pos = scan
          val curIndent = indents.last()
          if (indent > curIndent) {
            indents.addLast(indent)
            tokens.add(Token(TokType.INDENT, "", line))
          } else {
            while (indent < indents.last()) {
              indents.removeLast()
              tokens.add(Token(TokType.DEDENT, "", line))
            }
          }
          atLineStart = false
          continue
        }

        val ch = src[pos]
        if (ch == ' ' || ch == '\t') {
          pos++
          continue
        }
        if (ch == '\\' && pos + 1 < src.length && src[pos + 1] == '\n') {
          pos += 2
          line++
          continue
        }
        if (ch == '#') {
          while (pos < src.length && src[pos] != '\n') pos++
          continue
        }
        if (ch == '\n') {
          if (parenDepth == 0 && tokens.lastOrNull()?.type != TokType.NEWLINE) {
            tokens.add(Token(TokType.NEWLINE, "", line))
          }
          pos++
          line++
          atLineStart = parenDepth == 0
          continue
        }

        // String prefixes: f, r, b, u (or combinations like fr, rf)
        val strStart = matchStringPrefix()
        if (strStart != null) {
          val (prefix, quoteOffset) = strStart
          pos += quoteOffset
          val isF = prefix.contains('f', ignoreCase = true)
          val isRaw = prefix.contains('r', ignoreCase = true)
          val tokLine = line
          val content = readStringLiteral(isRaw)
          tokens.add(Token(if (isF) TokType.FSTRING else TokType.STRING, content, tokLine))
          atLineStart = false
          continue
        }

        if (ch == '"' || ch == '\'') {
          val tokLine = line
          val content = readStringLiteral(isRaw = false)
          tokens.add(Token(TokType.STRING, content, tokLine))
          atLineStart = false
          continue
        }

        if (ch.isDigit() || (ch == '.' && pos + 1 < src.length && src[pos + 1].isDigit())) {
          val start = pos
          val tokLine = line
          if (ch == '0' && pos + 1 < src.length && (src[pos + 1] == 'x' || src[pos + 1] == 'X' || src[pos + 1] == 'b' || src[pos + 1] == 'B')) {
            pos += 2
            while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
          } else {
            while (pos < src.length && (src[pos].isDigit() || src[pos] == '.' || src[pos] == '_')) pos++
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
              pos++
              if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
              while (pos < src.length && src[pos].isDigit()) pos++
            }
          }
          tokens.add(Token(TokType.NUMBER, src.substring(start, pos).replace("_", ""), tokLine))
          atLineStart = false
          continue
        }

        if (ch.isLetter() || ch == '_') {
          val start = pos
          val tokLine = line
          while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
          tokens.add(Token(TokType.IDENT, src.substring(start, pos), tokLine))
          atLineStart = false
          continue
        }

        val three = if (pos + 2 < src.length) src.substring(pos, pos + 3) else ""
        if (three in setOf("//=", "**=", "<<=", ">>=")) {
          tokens.add(Token(TokType.OP, three, line))
          pos += 3
          atLineStart = false
          continue
        }

        val two = if (pos + 1 < src.length) src.substring(pos, pos + 2) else ""
        if (two in setOf("==", "!=", "<=", ">=", "+=", "-=", "*=", "/=", "%=", "//", "**", "->", ":=", "<<", ">>")) {
          tokens.add(Token(TokType.OP, two, line))
          pos += 2
          atLineStart = false
          continue
        }

        if (ch == '(' || ch == '[' || ch == '{') parenDepth++
        if (ch == ')' || ch == ']' || ch == '}') parenDepth = (parenDepth - 1).coerceAtLeast(0)
        tokens.add(Token(TokType.OP, ch.toString(), line))
        pos++
        atLineStart = false
      }

      if (tokens.isNotEmpty() && tokens.last().type != TokType.NEWLINE) {
        tokens.add(Token(TokType.NEWLINE, "", line))
      }
      while (indents.size > 1) {
        indents.removeLast()
        tokens.add(Token(TokType.DEDENT, "", line))
      }
      tokens.add(Token(TokType.EOF, "", line))
      return tokens
    }

    private fun matchStringPrefix(): Pair<String, Int>? {
      val c1 = src[pos]
      if (c1 !in setOf('f', 'F', 'r', 'R', 'b', 'B', 'u', 'U')) return null
      if (pos + 1 < src.length && (src[pos + 1] == '"' || src[pos + 1] == '\'')) {
        return c1.toString() to 1
      }
      if (pos + 2 < src.length &&
        src[pos + 1] in setOf('f', 'F', 'r', 'R') &&
        (src[pos + 2] == '"' || src[pos + 2] == '\'')
      ) {
        return src.substring(pos, pos + 2) to 2
      }
      return null
    }

    private fun readStringLiteral(isRaw: Boolean): String {
      val quote = src[pos]
      val isTriple = pos + 2 < src.length && src[pos + 1] == quote && src[pos + 2] == quote
      pos += if (isTriple) 3 else 1
      val sb = StringBuilder()

      while (pos < src.length) {
        val ch = src[pos]
        if (isTriple) {
          if (ch == quote && pos + 2 < src.length && src[pos + 1] == quote && src[pos + 2] == quote) {
            pos += 3
            return sb.toString()
          }
          if (!isRaw && ch == '\\' && pos + 1 < src.length) {
            sb.append(decodeEscape(src[pos + 1]))
            pos += 2
            continue
          }
          if (ch == '\n') line++
          sb.append(ch)
          pos++
        } else {
          if (ch == quote) {
            pos++
            return sb.toString()
          }
          if (ch == '\n') return sb.toString()
          if (!isRaw && ch == '\\' && pos + 1 < src.length) {
            val esc = src[pos + 1]
            if (esc == '\n') {
              line++
              pos += 2
              continue
            }
            sb.append(decodeEscape(esc))
            pos += 2
            continue
          }
          sb.append(ch)
          pos++
        }
      }
      return sb.toString()
    }

    private fun decodeEscape(esc: Char): Char =
      when (esc) {
        'n' -> '\n'
        't' -> '\t'
        'r' -> '\r'
        '\\' -> '\\'
        '"' -> '"'
        '\'' -> '\''
        else -> esc
      }
  }

  class Parser(private val toks: List<Token>) {
    private var idx = 0

    private fun peek(offset: Int = 0): Token = toks.getOrElse(idx + offset) { toks.last() }
    private fun next(): Token = toks[idx++]
    private fun isOp(op: String, offset: Int = 0): Boolean =
      peek(offset).type == TokType.OP && peek(offset).text == op
    private fun isKw(kw: String, offset: Int = 0): Boolean =
      peek(offset).type == TokType.IDENT && peek(offset).text == kw
    private fun matchOp(op: String): Boolean {
      if (isOp(op)) { idx++; return true }
      return false
    }
    private fun matchKw(kw: String): Boolean {
      if (isKw(kw)) { idx++; return true }
      return false
    }
    private fun skipNewlines() {
      while (peek().type == TokType.NEWLINE || isOp(";")) next()
    }

    fun parseModule(): List<Stmt> {
      val list = mutableListOf<Stmt>()
      skipNewlines()
      while (peek().type != TokType.EOF) {
        list.addAll(parseStmtList())
        skipNewlines()
      }
      return list
    }

    private fun parseBlock(): List<Stmt> {
      skipNewlines()
      if (peek().type == TokType.INDENT) {
        next()
        val list = mutableListOf<Stmt>()
        skipNewlines()
        while (peek().type != TokType.DEDENT && peek().type != TokType.EOF) {
          list.addAll(parseStmtList())
          skipNewlines()
        }
        if (peek().type == TokType.DEDENT) next()
        return list
      }
      return parseStmtList()
    }

    private fun parseStmtList(): List<Stmt> {
      val out = mutableListOf<Stmt>()
      out.addAll(parseSingleStmtOrImports())
      while (matchOp(";")) {
        if (peek().type == TokType.NEWLINE || peek().type == TokType.EOF || peek().type == TokType.DEDENT) break
        out.addAll(parseSingleStmtOrImports())
      }
      return out
    }

    private fun parseSingleStmtOrImports(): List<Stmt> {
      while (peek().type == TokType.NEWLINE) next()
      if (isKw("import")) {
        val line = peek().line
        next()
        val out = mutableListOf<Stmt>()
        while (true) {
          val mod = readDottedName()
          val alias = if (matchKw("as")) next().text else null
          if (mod.isNotEmpty()) {
            out.add(ImportStmt(mod, alias, emptyList(), line))
          }
          if (!matchOp(",")) break
        }
        return if (out.isEmpty()) listOf(PassStmt(line)) else out
      }
      return listOf(parseStmt())
    }

    private fun parseStmt(): Stmt {
      while (peek().type == TokType.NEWLINE) next()
      val decorators = mutableListOf<String>()
      while (matchOp("@")) {
        val dName = readDottedName()
        if (matchOp("(")) skipBalanced("(", ")")
        decorators.add(dName)
        while (peek().type == TokType.NEWLINE) next()
      }

      val t = peek()
      val line = t.line
      if (t.type == TokType.IDENT) {
        when (t.text) {
          "if" -> {
            next()
            val branches = mutableListOf<Pair<Expr, List<Stmt>>>()
            val c1 = parseExpr(); matchOp(":"); branches.add(c1 to parseBlock())
            while (peek().type == TokType.NEWLINE) next()
            while (matchKw("elif")) {
              val c = parseExpr(); matchOp(":"); branches.add(c to parseBlock())
              while (peek().type == TokType.NEWLINE) next()
            }
            val elseBody = if (matchKw("else")) { matchOp(":"); parseBlock() } else emptyList()
            return IfStmt(branches, elseBody, line)
          }
          "while" -> {
            next()
            val cond = parseExpr(); matchOp(":")
            val body = parseBlock()
            while (peek().type == TokType.NEWLINE) next()
            val elseBody = if (matchKw("else")) { matchOp(":"); parseBlock() } else emptyList()
            return WhileStmt(cond, body, elseBody, line)
          }
          "for" -> {
            next()
            val targets = parseTargetNameList()
            matchKw("in")
            val iter = parseTupleOrExpr(stopBeforeColon = true)
            matchOp(":")
            val body = parseBlock()
            while (peek().type == TokType.NEWLINE) next()
            val elseBody = if (matchKw("else")) { matchOp(":"); parseBlock() } else emptyList()
            return ForStmt(targets, iter, body, elseBody, line)
          }
          "def" -> {
            next()
            val name = next().text
            matchOp("(")
            val params = parseParamList(")")
            if (matchOp("->")) skipTypeAnnotationUntil(":")
            matchOp(":")
            return DefStmt(name, params, parseBlock(), decorators, line)
          }
          "class" -> {
            next()
            val name = next().text
            val bases = mutableListOf<Expr>()
            if (matchOp("(")) {
              while (!matchOp(")") && peek().type != TokType.EOF) {
                if (peek().type == TokType.IDENT && isOp("=", 1)) {
                  next(); next(); parseExpr()
                } else {
                  bases.add(parseExpr())
                }
                matchOp(",")
              }
            }
            matchOp(":")
            return ClassStmt(name, bases, parseBlock(), decorators, line)
          }
          "with" -> {
            next()
            val items = mutableListOf<Pair<Expr, String?>>()
            do {
              val ctx = parseExpr()
              val alias = if (matchKw("as")) next().text else null
              items.add(ctx to alias)
            } while (matchOp(","))
            matchOp(":")
            return WithStmt(items, parseBlock(), line)
          }
          "try" -> {
            next(); matchOp(":")
            val tb = parseBlock()
            while (peek().type == TokType.NEWLINE) next()
            val excepts = mutableListOf<Pair<String?, List<Stmt>>>()
            while (matchKw("except")) {
              var asVar: String? = null
              while (!isOp(":") && peek().type != TokType.EOF) {
                if (matchKw("as")) {
                  asVar = next().text
                } else {
                  next()
                }
              }
              matchOp(":")
              excepts.add(asVar to parseBlock())
              while (peek().type == TokType.NEWLINE) next()
            }
            val elseBody = if (matchKw("else")) { matchOp(":"); parseBlock() } else emptyList()
            while (peek().type == TokType.NEWLINE) next()
            val finallyBody = if (matchKw("finally")) { matchOp(":"); parseBlock() } else emptyList()
            return TryStmt(tb, excepts, elseBody, finallyBody, line)
          }
          "return" -> {
            next()
            val expr =
              if (peek().type == TokType.NEWLINE || peek().type == TokType.EOF || peek().type == TokType.DEDENT || isOp(";")) null
              else parseTupleOrExpr()
            return ReturnStmt(expr, line)
          }
          "raise" -> {
            next()
            val expr =
              if (peek().type == TokType.NEWLINE || peek().type == TokType.EOF || peek().type == TokType.DEDENT || isOp(";")) null
              else parseExpr()
            return RaiseStmt(expr, line)
          }
          "assert" -> {
            next()
            val cond = parseExpr()
            val msg = if (matchOp(",")) parseExpr() else null
            return AssertStmt(cond, msg, line)
          }
          "del" -> {
            next()
            return DelStmt(parsePostfix(), line)
          }
          "break" -> { next(); return BreakStmt(line) }
          "continue" -> { next(); return ContinueStmt(line) }
          "pass" -> { next(); return PassStmt(line) }
          "global", "nonlocal" -> {
            next()
            while (peek().type != TokType.NEWLINE && peek().type != TokType.EOF && !isOp(";")) next()
            return PassStmt(line)
          }
          "import" -> {
            next()
            val mod = readDottedName()
            val alias = if (matchKw("as")) next().text else null
            // Consume comma-separated imports cleanly if present
            while (matchOp(",")) {
              readDottedName()
              if (matchKw("as")) next()
            }
            return ImportStmt(mod, alias, emptyList(), line)
          }
          "from" -> {
            next()
            val mod = readDottedName()
            matchKw("import")
            val names = mutableListOf<Pair<String, String>>()
            val hasParen = matchOp("(")
            if (matchOp("*")) {
              names.add("*" to "*")
            } else {
              while (peek().type != TokType.NEWLINE && peek().type != TokType.EOF && !isOp(";")) {
                if (hasParen && matchOp(")")) break
                val n = next().text
                val a = if (matchKw("as")) next().text else n
                names.add(n to a)
                if (!matchOp(",")) {
                  if (hasParen) matchOp(")")
                  break
                }
              }
            }
            return ImportStmt(mod, null, names, line)
          }
        }
      }

      val lhs = parseTupleOrExpr()
      // Support variable type annotation: x: int = 5 or x: List[int]
      if (isOp(":") && (lhs is VarExpr || lhs is AttrExpr)) {
        next()
        skipTypeAnnotationUntil("=", "\n", ";")
      }
      val op = peek()
      if (op.type == TokType.OP && op.text in setOf("=", "+=", "-=", "*=", "/=", "%=", "//=", "**=")) {
        next()
        val rhs = parseTupleOrExpr()
        return AssignStmt(lhs, op.text, rhs, line)
      }
      return ExprStmt(lhs, line)
    }

    private fun parseTargetNameList(): List<String> {
      val hasParen = matchOp("(")
      val list = mutableListOf<String>()
      while (peek().type != TokType.EOF) {
        if (hasParen && matchOp(")")) break
        if (matchOp("(")) {
          list.addAll(parseTargetNameList())
        } else if (peek().type == TokType.IDENT && !isKw("in")) {
          list.add(next().text)
        } else {
          break
        }
        if (!matchOp(",")) {
          if (hasParen) matchOp(")")
          break
        }
      }
      return list
    }

    private fun parseParamList(closingOp: String, allowAnnotations: Boolean = true): List<ParamSpec> {
      val params = mutableListOf<ParamSpec>()
      while (!matchOp(closingOp) && peek().type != TokType.EOF) {
        if (matchOp("/") || matchOp("*")) {
          if (peek().type == TokType.IDENT) {
            val vName = next().text
            if (allowAnnotations && matchOp(":")) skipTypeAnnotationUntil(",", "=", closingOp)
            params.add(ParamSpec(vName, null, isVarArg = true))
          }
          matchOp(",")
          continue
        }
        if (matchOp("**")) {
          if (peek().type == TokType.IDENT) {
            val kwName = next().text
            if (allowAnnotations && matchOp(":")) skipTypeAnnotationUntil(",", closingOp)
            params.add(ParamSpec(kwName, null, isKwArg = true))
          }
          matchOp(",")
          continue
        }
        if (peek().type != TokType.IDENT) {
          next()
          continue
        }
        val pName = next().text
        if (allowAnnotations && matchOp(":")) skipTypeAnnotationUntil("=", ",", closingOp)
        val defVal = if (matchOp("=")) parseExpr() else null
        params.add(ParamSpec(pName, defVal))
        matchOp(",")
      }
      return params
    }

    private fun skipTypeAnnotationUntil(vararg stops: String) {
      var depth = 0
      while (peek().type != TokType.EOF && peek().type != TokType.NEWLINE) {
        val t = peek()
        if (depth == 0 && ((t.type == TokType.OP && t.text in stops) || (t.type == TokType.NEWLINE && "\n" in stops))) {
          break
        }
        if (t.type == TokType.OP && t.text in setOf("(", "[", "{")) depth++
        if (t.type == TokType.OP && t.text in setOf(")", "]", "}")) depth = (depth - 1).coerceAtLeast(0)
        next()
      }
    }

    private fun skipBalanced(open: String, close: String) {
      var depth = 1
      while (depth > 0 && peek().type != TokType.EOF) {
        val t = next()
        if (t.type == TokType.OP && t.text == open) depth++
        if (t.type == TokType.OP && t.text == close) depth--
      }
    }

    private fun readDottedName(): String {
      while (matchOp(".")) { /* relative import dot */ }
      if (peek().type != TokType.IDENT) return ""
      val sb = StringBuilder(next().text)
      while (matchOp(".")) {
        if (peek().type == TokType.IDENT) sb.append('.').append(next().text)
      }
      return sb.toString()
    }

    private fun parseTupleOrExpr(stopBeforeColon: Boolean = false): Expr {
      val first = parseExpr()
      if (!matchOp(",")) return first
      val items = mutableListOf(first)
      while (peek().type != TokType.NEWLINE && peek().type != TokType.EOF && peek().type != TokType.DEDENT) {
        if (isOp(")") || isOp("]") || isOp("}") || isOp(";")) break
        if (stopBeforeColon && isOp(":")) break
        if (peek().type == TokType.OP && peek().text in setOf("=", "+=", "-=", "*=", "/=", "%=", "//=", "**=")) break
        items.add(parseExpr())
        if (!matchOp(",")) break
      }
      return ListExpr(items, isTuple = true)
    }

    private fun parseExpr(): Expr {
      if (matchKw("lambda")) {
        val params =
          if (isOp(":")) {
            next(); emptyList()
          } else {
            parseParamList(":", allowAnnotations = false)
          }
        return LambdaExpr(params, parseExpr())
      }
      val expr = parseOr()
      if (matchKw("if")) {
        val cond = parseOr()
        matchKw("else")
        val falseExpr = parseExpr()
        return TernaryExpr(expr, cond, falseExpr)
      }
      return expr
    }

    private fun parseOr(): Expr {
      var e = parseAnd()
      while (matchKw("or")) e = BinExpr(e, "or", parseAnd())
      return e
    }

    private fun parseAnd(): Expr {
      var e = parseNot()
      while (matchKw("and")) e = BinExpr(e, "and", parseNot())
      return e
    }

    private fun parseNot(): Expr = if (matchKw("not")) UnaryExpr("not", parseNot()) else parseCmp()

    private fun parseCmp(): Expr {
      var e = parseBitOr()
      while (true) {
        val t = peek()
        val op =
          when {
            t.type == TokType.OP && t.text in setOf("==", "!=", "<", "<=", ">", ">=") -> { next(); t.text }
            t.type == TokType.IDENT && t.text == "in" -> { next(); "in" }
            t.type == TokType.IDENT && t.text == "not" && isKw("in", 1) -> { next(); next(); "not in" }
            t.type == TokType.IDENT && t.text == "is" -> { next(); if (matchKw("not")) "is not" else "is" }
            else -> break
          }
        e = BinExpr(e, op, parseBitOr())
      }
      return e
    }

    private fun parseBitOr(): Expr {
      var e = parseBitXor()
      while (matchOp("|")) e = BinExpr(e, "|", parseBitXor())
      return e
    }

    private fun parseBitXor(): Expr {
      var e = parseBitAnd()
      while (matchOp("^")) e = BinExpr(e, "^", parseBitAnd())
      return e
    }

    private fun parseBitAnd(): Expr {
      var e = parseShift()
      while (matchOp("&")) e = BinExpr(e, "&", parseShift())
      return e
    }

    private fun parseShift(): Expr {
      var e = parseAdd()
      while (peek().type == TokType.OP && peek().text in setOf("<<", ">>")) {
        val op = next().text
        e = BinExpr(e, op, parseAdd())
      }
      return e
    }

    private fun parseAdd(): Expr {
      var e = parseMul()
      while (peek().type == TokType.OP && peek().text in setOf("+", "-")) {
        val op = next().text
        e = BinExpr(e, op, parseMul())
      }
      return e
    }

    private fun parseMul(): Expr {
      var e = parseUnary()
      while (peek().type == TokType.OP && peek().text in setOf("*", "/", "//", "%", "**")) {
        val op = next().text
        e = BinExpr(e, op, parseUnary())
      }
      return e
    }

    private fun parseUnary(): Expr {
      if (peek().type == TokType.OP && peek().text in setOf("-", "+", "~")) {
        return UnaryExpr(next().text, parseUnary())
      }
      return parsePostfix()
    }

    private fun parsePostfix(): Expr {
      var e = parsePrimary()
      while (true) {
        when {
          matchOp(".") -> e = AttrExpr(e, next().text)
          matchOp("[") -> {
            val first = if (isOp(":")) null else parseExpr()
            if (matchOp(":")) {
              val second = if (isOp(":") || isOp("]")) null else parseExpr()
              val step = if (matchOp(":")) { if (isOp("]")) null else parseExpr() } else null
              matchOp("]")
              e = SliceExpr(e, first, second, step)
            } else {
              matchOp("]")
              e = IndexExpr(e, first ?: LitExpr(0))
            }
          }
          matchOp("(") -> {
            val args = mutableListOf<CallArg>()
            while (!matchOp(")") && peek().type != TokType.EOF) {
              when {
                matchOp("**") -> args.add(CallArg(null, parseExpr(), isDoubleStar = true))
                matchOp("*") -> args.add(CallArg(null, parseExpr(), isStar = true))
                peek().type == TokType.IDENT && isOp("=", 1) -> {
                  val k = next().text; next()
                  args.add(CallArg(k, parseExpr()))
                }
                else -> args.add(CallArg(null, parseExpr()))
              }
              matchOp(",")
            }
            e = CallExpr(e, args)
          }
          else -> break
        }
      }
      return e
    }

    private fun parsePrimary(): Expr {
      val t = peek()
      return when (t.type) {
        TokType.NUMBER -> {
          next()
          val num: Any =
            when {
              t.text.startsWith("0x", true) -> t.text.drop(2).toIntOrNull(16) ?: 0
              t.text.startsWith("0b", true) -> t.text.drop(2).toIntOrNull(2) ?: 0
              t.text.contains('.') || t.text.contains('e', true) -> t.text.toDoubleOrNull() ?: 0.0
              else -> t.text.toIntOrNull() ?: t.text.toLongOrNull()?.toInt() ?: 0
            }
          LitExpr(num)
        }
        TokType.STRING -> { next(); LitExpr(t.text) }
        TokType.FSTRING -> { next(); FStringExpr(t.text) }
        TokType.IDENT -> { next(); VarExpr(t.text) }
        TokType.OP -> {
          when (t.text) {
            "(" -> {
              next()
              if (matchOp(")")) return ListExpr(emptyList(), isTuple = true)
              val first = parseExpr()
              if (isKw("for")) {
                // Generator expression -> treat as list comprehension
                matchKw("for")
                val targets = parseTargetNameList()
                matchKw("in")
                val iter = parseOr()
                val cond = if (matchKw("if")) parseExpr() else null
                matchOp(")")
                return ListCompExpr(first, targets, iter, cond)
              }
              if (matchOp(",")) {
                val items = mutableListOf(first)
                while (!isOp(")") && peek().type != TokType.EOF) {
                  items.add(parseExpr())
                  if (!matchOp(",")) break
                }
                matchOp(")")
                ListExpr(items, isTuple = true)
              } else {
                matchOp(")")
                first
              }
            }
            "[" -> {
              next()
              if (matchOp("]")) return ListExpr(emptyList())
              val first = parseExpr()
              if (matchKw("for")) {
                val targets = parseTargetNameList()
                matchKw("in")
                val iter = parseOr()
                val cond = if (matchKw("if")) parseExpr() else null
                matchOp("]")
                return ListCompExpr(first, targets, iter, cond)
              }
              val items = mutableListOf(first)
              while (matchOp(",")) {
                if (isOp("]")) break
                items.add(parseExpr())
              }
              matchOp("]")
              ListExpr(items)
            }
            "{" -> {
              next()
              if (matchOp("}")) return DictExpr(emptyList())
              val first = parseExpr()
              if (matchOp(":")) {
                val firstVal = parseExpr()
                if (matchKw("for")) {
                  val targets = parseTargetNameList()
                  matchKw("in")
                  val iter = parseOr()
                  val cond = if (matchKw("if")) parseExpr() else null
                  matchOp("}")
                  return DictCompExpr(first, firstVal, targets, iter, cond)
                }
                val entries = mutableListOf(first to firstVal)
                while (matchOp(",")) {
                  if (isOp("}")) break
                  val k = parseExpr(); matchOp(":"); val v = parseExpr()
                  entries.add(k to v)
                }
                matchOp("}")
                return DictExpr(entries)
              } else {
                val items = mutableListOf(first)
                while (matchOp(",")) {
                  if (isOp("}")) break
                  items.add(parseExpr())
                }
                matchOp("}")
                return SetExpr(items)
              }
            }
            else -> { next(); LitExpr(null) }
          }
        }
        else -> { next(); LitExpr(null) }
      }
    }
  }
}
