# Shared helpers for the native build scripts. Source it, do not run it.
# Works in bash on macOS, Linux and Windows (Git Bash); needs only a JDK and coreutils.

MAIN_CLASS="com.fantamomo.git.rewriter.MainKt"

is_windows() {
  case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) return 0 ;; *) return 1 ;; esac
}

# native_path <path>: the path as programs on this OS expect it (C:\... on Windows).
native_path() {
  if is_windows; then cygpath -w "$1"; else printf '%s' "$1"; fi
}

# classpath_separator: ';' on Windows, ':' elsewhere.
classpath_separator() {
  if is_windows; then printf ';'; else printf ':'; fi
}

# tool <name>: the JDK tool from GRAALVM_HOME or JAVA_HOME, or from PATH.
tool() {
  local home="${GRAALVM_HOME:-${JAVA_HOME:-}}" ext
  if [[ -n "$home" ]]; then
    for ext in "" .exe .cmd; do
      if [[ -f "$home/bin/$1$ext" ]]; then printf '%s' "$home/bin/$1$ext"; return; fi
    done
  fi
  printf '%s' "$1"
}

# extract_classpath <executable-jar> <dir>
# Unpacks the libraries of the executable jar (Spring Boot loader layout) into <dir>/lib
# and prints them as a classpath, so the GraalVM tools see plain jars instead of nested ones.
extract_classpath() {
  local jar="$1" dir="$2" jartool
  jartool="$(tool jar)"
  rm -rf -- "$dir/lib" "$dir/boot"
  mkdir -p -- "$dir/lib" "$dir/boot"
  (cd -- "$dir/boot" && "$jartool" xf "$(native_path "$jar")" BOOT-INF/lib)
  mv -- "$dir"/boot/BOOT-INF/lib/*.jar "$dir/lib/"
  rm -rf -- "$dir/boot"

  local sep cp="" f entry
  sep="$(classpath_separator)"
  for f in "$dir"/lib/*.jar; do
    entry="$f"
    # A class from a signed jar (JGit) keeps its signers' certificates in the image, which
    # native-image cannot store. Unpack such a jar into a directory without the signature files.
    if "$jartool" tf "$(native_path "$f")" | grep -E '^META-INF/[^/]+\.(SF|RSA|DSA|EC)$' >/dev/null; then
      entry="${f%.jar}"
      mkdir -p -- "$entry"
      (cd -- "$entry" && "$jartool" xf "$(native_path "$f")")
      rm -f -- "$entry"/META-INF/*.SF "$entry"/META-INF/*.RSA "$entry"/META-INF/*.DSA "$entry"/META-INF/*.EC
    fi
    cp="${cp:+$cp$sep}$(native_path "$entry")"
  done
  printf '%s' "$cp"
}
