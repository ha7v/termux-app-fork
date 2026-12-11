#!/usr/bin/env python3
"""Rebuild the section 6 fixture against any checkout without changing its sources."""
import argparse
import json
import os
from pathlib import Path
import platform
import subprocess


HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent


def run(command, **kwargs):
    return subprocess.run([str(arg) for arg in command], check=True, text=True, **kwargs)


def instrument(path, destination, method, marker, counter):
    text = path.read_text()
    start = text.index(method)
    position = text.index(marker, start) + len(marker)
    text = text[:position] + "\n            " + counter + "++;" + text[position:]
    declaration = "public final class " + path.stem + " {"
    assert text.count(declaration) == 1
    text = text.replace(declaration, declaration + "\n    public static long " + counter + ";", 1)
    destination.write_text(text)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, default=REPO, help="Checkout to measure (default: this repo)")
    parser.add_argument("--output", type=Path, required=True, help="Persistent directory for logs, classes and JSONL")
    parser.add_argument("--verify", action="store_true", help="Enforce optimization goals on the candidate")
    args = parser.parse_args()
    source = args.source.resolve()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    classpath_file = output / "classpath.txt"
    with (output / "gradle.log").open("w") as log:
        run([REPO / "gradlew", "--offline", "--console=plain", "--init-script", HERE / "classpath.init.gradle",
             "-PterminalCoreClasspathFile=" + str(classpath_file), "terminalCoreBenchmarkClasspath"],
            cwd=REPO, stdout=log, stderr=subprocess.STDOUT)
    dependencies = os.pathsep.join(classpath_file.read_text().splitlines())
    classes = output / "classes"
    counted = output / "counted-classes"
    generated = output / "instrumented-source"
    for directory in (classes, counted, generated):
        directory.mkdir(exist_ok=True)
    production = source / "terminal-emulator/src/main/java"
    sources = sorted(production.rglob("*.java"))
    sources += [source / "terminal-emulator/src/test/java/com/termux/terminal/TerminalTestCase.java",
                HERE / "TerminalCoreBenchmark.java"]
    run(["javac", "-encoding", "UTF-8", "-cp", dependencies, "-d", classes, *sources])
    runtime = str(classes) + os.pathsep + dependencies
    row = production / "com/termux/terminal/TerminalRow.java"
    instrument(row, generated / row.name, "public int findStartOfColumn(int column)",
               "while (true) {", "benchmarkColumnScanSteps")
    buffer = production / "com/termux/terminal/TerminalBuffer.java"
    mapping = "public int externalToInternalRow(int externalRow)"
    instrument(buffer, generated / buffer.name, mapping, mapping + " {", "benchmarkRowVisits")
    run(["javac", "-encoding", "UTF-8", "-cp", runtime, "-d", counted,
         generated / row.name, generated / buffer.name])
    jvm = ["java", "-Xms256m", "-Xmx256m", "-XX:+UseSerialGC"]
    metadata = {
        "source": str(source),
        "revision": run(["git", "-C", source, "rev-parse", "HEAD"], capture_output=True).stdout.strip(),
        "source_diff": run(["git", "-C", source, "diff", "--stat"], capture_output=True).stdout.strip(),
        "java": run(["java", "-version"], capture_output=True).stderr.strip(),
        "platform": platform.platform(),
        "jvm": jvm[1:],
        "verify": args.verify,
    }
    (output / "metadata.json").write_text(json.dumps(metadata, indent=2) + "\n")
    with (output / "results.jsonl").open("w") as results:
        for mode, classpath in (("counts", str(counted) + os.pathsep + runtime), ("measure", runtime)):
            measured = run([*jvm, "-cp", classpath, "com.termux.terminal.TerminalCoreBenchmark", mode,
                            "verify" if args.verify else "baseline"], capture_output=True)
            results.write(measured.stdout)
            results.flush()
            print(measured.stdout, end="", flush=True)
            if measured.stderr:
                print(measured.stderr, end="")


if __name__ == "__main__":
    main()
