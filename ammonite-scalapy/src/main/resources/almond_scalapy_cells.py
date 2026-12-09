"""Runs the Python cells of Almond notebooks, or the Python commands of the Ammonite REPL
(`%%python` cells), via ScalaPy.

Loaded once by `almond.scalapy.PythonCells.init`, as the `almond_scalapy_cells` module. The cells run
in `user_ns`, the globals of ScalaPy, so that what they define is visible from Scala via
`py.Dynamic.global`, and the other way around.

Also provides a matplotlib backend (`module://almond_scalapy_cells_mpl_backend`), that displays
figures in the cell outputs.
"""

import ast
import base64
import builtins
import ctypes
import importlib.abc
import importlib.util
import io
import json
import linecache
import os
import sys
import threading
import traceback

# Set by init
user_ns = None
_stdout_cb = None
_stderr_cb = None
_display_cb = None

_cell_count = 0
_running_thread = None


class _Stream(io.TextIOBase):
    """Sends what's written to it to a JVM callback, which sends it to the current cell output

    Output is sent line by line, and when flushed. The cells flush the streams when they end.
    """

    def __init__(self, name, callback_name):
        self._name = name
        self._callback_name = callback_name
        self._buffer = []
        self._lock = threading.Lock()

    @property
    def name(self):
        return self._name

    @property
    def encoding(self):
        return "utf-8"

    def writable(self):
        return True

    def isatty(self):
        return False

    def _send(self, s):
        if s:
            globals()[self._callback_name](s)

    def write(self, s):
        if not isinstance(s, str):
            raise TypeError("write() argument must be str, not " + type(s).__name__)
        with self._lock:
            idx = s.rfind("\n")
            if idx < 0:
                self._buffer.append(s)
                to_send = ""
            else:
                self._buffer.append(s[:idx + 1])
                to_send = "".join(self._buffer)
                self._buffer = [s[idx + 1:]] if idx + 1 < len(s) else []
        self._send(to_send)
        return len(s)

    def flush(self):
        with self._lock:
            to_send = "".join(self._buffer)
            self._buffer = []
        self._send(to_send)


def _flush_streams():
    for stream in (sys.stdout, sys.stderr):
        if isinstance(stream, _Stream):
            stream.flush()


def init(ns, stdout_cb, stderr_cb, display_cb, inline_figures=True):
    """Sets up the module

    inline_figures tells whether matplotlib figures should be displayed when cells end, via a
    backend of ours, unless MPLBACKEND says otherwise. If false, matplotlib uses its own default
    backend, like in the Python REPL.
    """
    global user_ns, _stdout_cb, _stderr_cb, _display_cb
    user_ns = ns
    _stdout_cb = stdout_cb
    _stderr_cb = stderr_cb
    _display_cb = display_cb

    sys.stdout = _Stream("<stdout>", "_stdout_cb")
    sys.stderr = _Stream("<stderr>", "_stderr_cb")
    builtins.display = display

    if inline_figures:
        _setup_matplotlib()


# Displays

_mimetypes = [
    ("text/html", "_repr_html_"),
    ("text/markdown", "_repr_markdown_"),
    ("image/svg+xml", "_repr_svg_"),
    ("image/png", "_repr_png_"),
    ("image/jpeg", "_repr_jpeg_"),
    ("text/latex", "_repr_latex_"),
    ("application/json", "_repr_json_"),
    ("application/javascript", "_repr_javascript_"),
]


def _is_figure(obj):
    mpl_figure = sys.modules.get("matplotlib.figure")
    return mpl_figure is not None and isinstance(obj, mpl_figure.Figure)


def _figure_png(fig):
    buf = io.BytesIO()
    # No "Software" metadata, so that the PNG doesn't depend on the matplotlib version
    fig.savefig(buf, format="png", bbox_inches="tight", metadata={"Software": None})
    return base64.b64encode(buf.getvalue()).decode("ascii")


def _add(data, json_mimes, mime, value):
    if value is None:
        return
    if isinstance(value, (bytes, bytearray)):
        value = base64.b64encode(bytes(value)).decode("ascii")
    if isinstance(value, str):
        data.append((mime, value))
    else:
        data.append((mime, json.dumps(value)))
        json_mimes.append(mime)


def format_display(obj):
    """Formats an object for display

    Returns a tuple (data, json_mimes, metadata), where data is a list of (MIME type, content),
    json_mimes is the list of the MIME types of data whose content is JSON, and metadata is a list
    of (MIME type, JSON metadata).
    """
    data = []
    json_mimes = []
    metadata = []

    if _is_figure(obj):
        data.append(("image/png", _figure_png(obj)))
    else:
        bundle_method = getattr(obj, "_repr_mimebundle_", None)
        if callable(bundle_method) and not isinstance(obj, type):
            bundle = bundle_method()
            if isinstance(bundle, tuple) and len(bundle) == 2:
                bundle, md = bundle
            else:
                md = None
            for mime, value in (bundle or {}).items():
                if mime != "text/plain":
                    _add(data, json_mimes, mime, value)
            for mime, value in (md or {}).items():
                metadata.append((mime, json.dumps(value)))
        for mime, method_name in _mimetypes:
            if any(m == mime for m, _ in data):
                continue
            method = getattr(obj, method_name, None)
            if not callable(method) or isinstance(obj, type):
                continue
            value = method()
            if isinstance(value, tuple) and len(value) == 2:
                value, md = value
                if md is not None:
                    metadata.append((mime, json.dumps(md)))
            _add(data, json_mimes, mime, value)

    data.append(("text/plain", repr(obj)))
    return data, json_mimes, metadata


def display(*objs):
    """Displays objects in the current cell output, like IPython's display"""
    _flush_streams()
    for obj in objs:
        data, json_mimes, metadata = format_display(obj)
        _display_cb(data, json_mimes, metadata)


# matplotlib

BACKEND_MODULE = "almond_scalapy_cells_mpl_backend"
BACKEND = "module://" + BACKEND_MODULE


def _setup_matplotlib():
    if not any(isinstance(finder, _BackendFinder) for finder in sys.meta_path):
        sys.meta_path.append(_BackendFinder())
    if "MPLBACKEND" in os.environ:
        return
    os.environ["MPLBACKEND"] = BACKEND
    if "matplotlib" in sys.modules:
        sys.modules["matplotlib"].use(BACKEND)


def _uses_our_backend():
    mpl = sys.modules.get("matplotlib")
    if mpl is None:
        return False
    try:
        return mpl.get_backend() == BACKEND
    except Exception:
        return False


def flush_figures():
    """Displays the figures created during the current cell, then closes them"""
    plt = sys.modules.get("matplotlib.pyplot")
    if plt is None or not _uses_our_backend():
        return
    try:
        for num in plt.get_fignums():
            display(plt.figure(num))
    finally:
        plt.close("all")


def show(*args, **kwargs):
    flush_figures()


class _BackendFinder(importlib.abc.MetaPathFinder, importlib.abc.Loader):
    """Creates the matplotlib backend module when matplotlib loads it

    The module isn't created upfront, as it needs to import matplotlib.
    """

    def find_spec(self, fullname, path, target=None):
        if fullname == BACKEND_MODULE:
            return importlib.util.spec_from_loader(fullname, self)
        return None

    def create_module(self, spec):
        return None

    def exec_module(self, module):
        from matplotlib.backends.backend_agg import FigureCanvasAgg
        module.FigureCanvas = FigureCanvasAgg
        module.show = show


# Running cells

def _assigned_names(target, names):
    if isinstance(target, ast.Name):
        names.append(target.id)
    elif isinstance(target, (ast.Tuple, ast.List)):
        for elt in target.elts:
            _assigned_names(elt, names)
    elif isinstance(target, ast.Starred):
        _assigned_names(target.value, names)


class _NamedExprs(ast.NodeVisitor):
    """Collects the targets of walrus expressions, without looking into nested scopes"""

    def __init__(self, names):
        self.names = names

    def visit_NamedExpr(self, node):
        self.names.append(node.target.id)
        self.generic_visit(node)

    def visit_Lambda(self, node):
        pass

    def visit_FunctionDef(self, node):
        pass

    def visit_AsyncFunctionDef(self, node):
        pass

    def visit_ClassDef(self, node):
        pass

    def _comprehension(self, node):
        # walrus targets in comprehensions bind in the enclosing scope
        self.generic_visit(node)

    visit_ListComp = _comprehension
    visit_SetComp = _comprehension
    visit_DictComp = _comprehension
    visit_GeneratorExp = _comprehension


def _statement_names(stmts, names, include_imports):
    for stmt in stmts:
        if isinstance(stmt, ast.Assign):
            for target in stmt.targets:
                _assigned_names(target, names)
        elif isinstance(stmt, (ast.AnnAssign, ast.AugAssign)):
            _assigned_names(stmt.target, names)
        elif isinstance(stmt, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            names.append(stmt.name)
        elif isinstance(stmt, (ast.Import, ast.ImportFrom)):
            if include_imports:
                for alias in stmt.names:
                    if alias.name != "*":
                        names.append(alias.asname or alias.name.split(".")[0])
            continue
        elif isinstance(stmt, (ast.For, ast.AsyncFor)):
            _assigned_names(stmt.target, names)
        elif isinstance(stmt, (ast.With, ast.AsyncWith)):
            for item in stmt.items:
                if item.optional_vars is not None:
                    _assigned_names(item.optional_vars, names)

        if not isinstance(stmt, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            _NamedExprs(names).visit(stmt)

        # statements nested in top-level blocks bind module-level names too
        for field in ("body", "orelse", "finalbody"):
            nested = getattr(stmt, field, None)
            if isinstance(nested, list) and not isinstance(
                stmt, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)
            ):
                _statement_names(nested, names, include_imports)
        for handler in getattr(stmt, "handlers", None) or []:
            # "except ... as name" unbinds name at the end of the handler, so it's left out
            _statement_names(handler.body, names, include_imports)
        for case in getattr(stmt, "cases", None) or []:
            _statement_names(case.body, names, include_imports)


def bound_names(code, include_imports=False):
    """The names a cell binds at module level, in the order they first appear

    Names starting with '_' are left out. Returns an empty list if the cell doesn't parse - running
    it reports the syntax error.
    """
    try:
        tree = ast.parse(code)
    except SyntaxError:
        return []
    names = []
    _statement_names(tree.body, names, include_imports)
    seen = set()
    result = []
    for name in names:
        if name not in seen and not name.startswith("_"):
            seen.add(name)
            result.append(name)
    return result


def _error(exc_type, exc, tb):
    lines = []
    for chunk in traceback.format_exception(exc_type, exc, tb):
        lines.extend(chunk.rstrip("\n").split("\n"))
    evalue = str(exc)
    return ("error", (exc_type.__name__, evalue, lines))


def run_cell(code):
    """Runs the code of a cell in user_ns

    Returns ("ok", None) if the cell has no result, ("result", format_display(result)) if it has
    one, or ("error", (name, message, traceback lines)) if running it raised an exception.
    """
    global _cell_count, _running_thread
    _cell_count += 1
    filename = "<python-cell-" + str(_cell_count) + ">"
    linecache.cache[filename] = (len(code), None, code.splitlines(True), filename)

    _running_thread = threading.get_ident()
    try:
        try:
            tree = ast.parse(code, filename, "exec")
            last_expr = None
            if tree.body and isinstance(tree.body[-1], ast.Expr) and \
                    not code.rstrip().endswith(";"):
                last_expr = ast.Expression(tree.body.pop().value)
            exec(compile(tree, filename, "exec"), user_ns)
            result = None
            if last_expr is not None:
                result = eval(compile(last_expr, filename, "eval"), user_ns)
            if result is not None:
                user_ns["_"] = result
                return ("result", format_display(result))
            return ("ok", None)
        except BaseException:
            exc_type, exc, tb = sys.exc_info()
            if isinstance(exc, SyntaxError):
                # the frames are those of ast.parse, the message points at the faulty code
                tb = None
            # drop our own frame, so that the traceback starts in the cell code
            elif tb is not None and tb.tb_frame.f_code is run_cell.__code__:
                tb = tb.tb_next
            return _error(exc_type, exc, tb)
        finally:
            try:
                flush_figures()
            except BaseException:
                traceback.print_exc()
            _flush_streams()
    finally:
        _running_thread = None


def interrupt():
    """Raises KeyboardInterrupt in the thread running a cell, if any"""
    thread = _running_thread
    if thread is None:
        return False
    ctypes.pythonapi.PyThreadState_SetAsyncExc(
        ctypes.c_ulong(thread), ctypes.py_object(KeyboardInterrupt)
    )
    return True


def clear_interrupt(thread):
    """Drops a pending KeyboardInterrupt that interrupt couldn't deliver before a cell ended"""
    ctypes.pythonapi.PyThreadState_SetAsyncExc(ctypes.c_ulong(thread), None)


def current_thread_id():
    return threading.get_ident()


def has_global(name):
    return name in user_ns
