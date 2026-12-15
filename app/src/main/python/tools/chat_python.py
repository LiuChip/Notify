"""Fixed CPython entry point for chat. Interpret a small data-only AST, never eval/exec model code."""
import ast
import json
import math
import operator
import sys


class Unsupported(ValueError):
    pass


def require(condition):
    if not condition:
        raise Unsupported()


BINARY = {ast.Add: operator.add, ast.Sub: operator.sub, ast.Mult: operator.mul,
          ast.Div: operator.truediv, ast.FloorDiv: operator.floordiv,
          ast.Mod: operator.mod, ast.Pow: operator.pow}
COMPARE = {ast.Eq: operator.eq, ast.NotEq: operator.ne, ast.Lt: operator.lt,
           ast.LtE: operator.le, ast.Gt: operator.gt, ast.GtE: operator.ge,
           ast.In: lambda a, b: a in b, ast.NotIn: lambda a, b: a not in b}
FUNCTIONS = {f.__name__: f for f in (abs, min, max, sum, round, len, range, sorted,
                                      int, float, str, bool, list, tuple, set, all, any)}
MATH = {k: getattr(math, k) for k in ('sqrt', 'sin', 'cos', 'tan', 'log', 'log10', 'exp',
                                       'ceil', 'floor', 'gcd', 'fabs', 'degrees', 'radians')}
STRINGS = {k: getattr(str, k) for k in ('lower', 'upper', 'strip', 'split', 'splitlines',
                                         'startswith', 'endswith', 'count', 'find')}


class Calculator:
    def __init__(self, data):
        self.env = {'data': data}
        self.steps = 50000
        self.budget = 2_000_000

    def value(self, node):
        self.steps -= 1
        require(self.steps >= 0)
        result = self.visit(node)
        # Only plain bounded data can flow between expressions. Charge produced values,
        # including repeated references in nested collections, against one request budget.
        def charge(v, depth):
            require(depth < 12)
            if type(v) in (tuple, list, set, dict):
                require(len(v) <= 10000)
                for part in v:
                    charge(part, depth + 1)
                    if type(v) is dict:
                        charge(v[part], depth + 1)
            elif type(v) in (str, range):
                require(len(v) <= 10000)
                self.budget -= len(v)
            elif type(v) is int:
                require(v.bit_length() <= 4096)
            else:
                require(v is None or type(v) in (bool, float))
            self.budget -= 1
            require(self.budget >= 0)
        charge(result, 0)
        return result

    def binary(self, op, a, b):
        kind = type(op)
        require(kind in BINARY)
        if kind is ast.Pow:
            require(type(b) in (int, float) and abs(b) <= 1024)
        if kind is ast.Mod:
            require(type(a) in (int, float))  # no string formatting language
        if kind is ast.Mult:
            for x, y in ((a, b), (b, a)):
                if type(x) in (str, list, tuple):
                    require(type(y) is int and 0 <= y <= 10000 and y * len(x) <= 10000)
        return BINARY[kind](a, b)

    def visit(self, n):
        if isinstance(n, ast.Constant):
            return n.value
        if isinstance(n, ast.Name):
            return self.env[n.id]
        if isinstance(n, (ast.List, ast.Tuple)):
            values = [self.value(x) for x in n.elts]
            return values if isinstance(n, ast.List) else tuple(values)
        if isinstance(n, ast.Dict):
            return {self.value(k): self.value(v) for k, v in zip(n.keys, n.values)}
        if isinstance(n, ast.Subscript):
            return self.value(n.value)[self.value(n.slice)]
        if isinstance(n, ast.UnaryOp):
            return {ast.Not: operator.not_, ast.USub: operator.neg, ast.UAdd: operator.pos}[type(n.op)](self.value(n.operand))
        if isinstance(n, ast.BinOp):
            return self.binary(n.op, self.value(n.left), self.value(n.right))
        if isinstance(n, ast.Compare) and len(n.ops) == 1:
            return COMPARE[type(n.ops[0])](self.value(n.left), self.value(n.comparators[0]))
        if isinstance(n, ast.IfExp):
            return self.value(n.body if self.value(n.test) else n.orelse)
        if isinstance(n, (ast.ListComp, ast.GeneratorExp)) and len(n.generators) == 1:
            g = n.generators[0]
            require(isinstance(g.target, ast.Name) and not g.is_async)
            outer = self.env
            self.env = outer.copy()
            result = []
            for x in self.value(g.iter):
                self.env[g.target.id] = x
                if all(self.value(cond) for cond in g.ifs):
                    result.append(self.value(n.elt))
            self.env = outer
            return result
        if isinstance(n, ast.Attribute) and isinstance(n.value, ast.Name) and n.value.id == 'math':
            return {'pi': math.pi, 'e': math.e}[n.attr]
        if isinstance(n, ast.Call) and not n.keywords:
            f = n.func
            args = [self.value(x) for x in n.args]
            if isinstance(f, ast.Name):
                if f.id == 'print':
                    print(*args)
                    return None
                if f.id == 'round' and len(args) == 2:
                    require(abs(args[1]) <= 1000)
                if f.id == 'int':
                    require(len(args) == 1)
                return FUNCTIONS[f.id](*args)
            if isinstance(f, ast.Attribute):
                if isinstance(f.value, ast.Name) and f.value.id == 'math':
                    return MATH[f.attr](*args)
                if isinstance(f.value, ast.Name) and f.value.id == 'json' and f.attr == 'loads':
                    return json.loads(*args)
                text = self.value(f.value)
                require(type(text) is str)
                return STRINGS[f.attr](text, *args)
        raise Unsupported()

    def statements(self, nodes):
        for n in nodes:
            self.steps -= 1
            require(self.steps >= 0)
            if isinstance(n, ast.Import):
                require(all(x.name in ('math', 'json') and x.asname is None for x in n.names))
            elif isinstance(n, ast.Assign) and len(n.targets) == 1 and isinstance(n.targets[0], ast.Name):
                self.env[n.targets[0].id] = self.value(n.value)
            elif isinstance(n, ast.AugAssign) and isinstance(n.target, ast.Name):
                self.env[n.target.id] = self.value(ast.BinOp(left=n.target, op=n.op, right=n.value))
            elif isinstance(n, ast.Expr):
                self.value(n.value)
            elif isinstance(n, ast.If):
                self.statements(n.body if self.value(n.test) else n.orelse)
            elif isinstance(n, ast.For) and isinstance(n.target, ast.Name) and not n.orelse:
                for x in self.value(n.iter):
                    self.env[n.target.id] = x
                    self.statements(n.body)
            else:
                raise Unsupported()


def run(request):
    if 'dependency' in request:
        # The Android installer verifies and installs the pinned offline archive before launch.
        name = request['dependency']
        require(name in ('pypdf', 'openpyxl', 'et_xmlfile', 'defusedxml'))
        __import__(name)
        print(name)
    elif 'version' in request:
        print('Python', sys.version.split()[0])
    else:
        Calculator(request.get('data', '')).statements(ast.parse(request['code']).body)


if __name__ == '__main__':
    try:
        with open(sys.argv[1], encoding='utf-8') as stream:
            run(json.load(stream))
    except (Unsupported, KeyError):
        sys.exit(2)
    except Exception:
        sys.exit(1)
