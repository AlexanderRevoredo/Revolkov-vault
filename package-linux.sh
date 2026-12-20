#!/usr/bin/env bash
# Gera os pacotes do Linux em dist/:
#   revolkov-vault-<versão>-linux.jar    roda com "java -jar" (precisa do Java 21)
#   revolkov-vault_<versão>_<arq>.deb    instala no Ubuntu/Debian, com o Java dentro
#
#   ./package-linux.sh         os dois (compila e roda os testes antes)
#   ./package-linux.sh --jar   só o .jar
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

case "${1:-}" in
    ""|--jar) ;;
    *) echo "uso: $0 [--jar]" >&2; exit 2 ;;
esac
need() { command -v "$1" >/dev/null || { echo "Falta '$1'. Instale com: sudo apt install $2" >&2; exit 1; }; }
need mvn maven
if [[ "${1:-}" != "--jar" ]]; then
    need jpackage openjdk-21-jdk
    need fakeroot fakeroot
    need dpkg-deb dpkg
fi

mvn -B -ntp clean package
version=$(sed -n 's/^version=//p' target/classes/app-version.properties | tr -d '[:space:]')
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Versão inválida: '$version'" >&2; exit 1; }

mkdir -p dist
cp "target/password-manager-$version-linux.jar" "dist/revolkov-vault-$version-linux.jar"
echo "ok: dist/revolkov-vault-$version-linux.jar"
[[ "${1:-}" == "--jar" ]] && exit 0

# Sem estes dois o app instalaria e quebraria ao abrir (JavaFX) ou ao derivar a chave (Argon2id).
compgen -G "target/deps/javafx-graphics-*-linux*.jar" >/dev/null || { echo "JavaFX do Linux ausente em target/deps" >&2; exit 1; }
compgen -G "target/deps/bcprov-jdk18on-*.jar" >/dev/null || { echo "Bouncy Castle ausente em target/deps" >&2; exit 1; }

input=target/jpackage-input
mkdir -p "$input"
cp target/deps/*.jar "$input/"
cp "target/password-manager-$version.jar" "$input/revolkov-vault.jar"

# --linux-package-deps: bibliotecas que o JavaFX usa e o jpackage não enxerga (estão dentro dos .jar).
# --jlink-options: o padrão do jpackage usa --strip-debug, que exige o objcopy (binutils).
jpackage --type deb \
    --jlink-options "--strip-native-commands --strip-java-debug-attributes --no-man-pages --no-header-files" \
    --name revolkov-vault --app-version "$version" --vendor "Revolkov" \
    --description "Cofre local de credenciais" \
    --input "$input" --main-jar revolkov-vault.jar --main-class com.revolkov.vault.Launcher \
    --icon src/main/resources/icons/icon-256.png \
    --resource-dir packaging-resources/linux \
    --add-launcher revolkov-bridge=packaging-resources/linux/bridge-launcher.properties \
    --linux-shortcut --linux-menu-group "Utility;Security;" --linux-app-category utils \
    --linux-package-deps "libgtk-3-0t64 | libgtk-3-0, libgl1, libxxf86vm1" \
    --temp target/jpackage-temp --dest dist
echo "ok: $(ls dist/revolkov-vault_"$version"*.deb)"
