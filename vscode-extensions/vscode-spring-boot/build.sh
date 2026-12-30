#!/bin/bash
set -e -x

workdir=$(pwd)

# Usage: ./build.sh [pre-release] [skip-tests]
pre_release=false
maven_args=""
for arg in "$@"
do
  case "$arg" in
    pre-release) pre_release=true ;;
    skip-tests|--skip-tests|no-tests|--no-tests) maven_args="-DskipTests=true" ;;
    *) echo "Unknown option: $arg (supported: pre-release, skip-tests)" >&2; exit 1 ;;
  esac
done

# Build jdt.ls
# cd ${HOME}/git/eclipse.jdt.ls
# jdt_ls_repo=$(pwd)
# ./mvnw -Pserver-distro -Pupdate-site clean package

# Section below disabled for now. So we can work on the 'fallbacks' with missing or old vscode-java
# Build vscode-java
#cd ${HOME}/git/vscode-java
#rm -fr server
#mkdir server
#tar -xvzf ${jdt_ls_repo}/org.eclipse.jdt.ls.product/distro/jdt-language-server-*.tar.gz -C ./server
#npm install
#rm -fr *.vsix
#npm install -D vsce
#./node_modules/.bin/vsce package
#code --uninstall-extension redhat.java || echo "Not installed redhat.java"
#code --install-extension *.vsix

# Build spring boot ls
cd $workdir
./scripts/preinstall.sh $maven_args
npm install
rm -fr *.vsix
if [ "$pre_release" = true ]
then
  npm run vsce-pre-release-package
else
  npm run vsce-package
fi
rm -fr ${home}/.vscode/extensions/*vscode-spring-boot-*
code --install-extension *.vsix
