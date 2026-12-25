package com.sparrowwallet.sparrow.net.update;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Other tools verify our releases (the in-app updater, and packagers that rebuild an image around the AppImage), so the file names and the
 * MESSAGE.txt fields in release.yaml are a contract, written down in docs/ReleaseFormat.md. This reads the workflow and fails when they drift.
 */
class ReleaseFormatTest {
    private static String text(String file) throws IOException {
        Path path = Path.of(file);
        assertTrue(Files.isRegularFile(path), "run the tests from the project directory: " + file);
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    @Test
    void theAssetNamesAreTheOnesTheUpdaterAndPackagersExpect() throws IOException {
        String workflow = text(".github/workflows/release.yaml");
        for(String name : new String[] {ReleaseTrust.SUMS_ASSET, ReleaseTrust.MESSAGE_ASSET, ReleaseTrust.SIGNATURE_ASSET}) {
            assertTrue(workflow.contains(name), name + " is not mentioned in release.yaml");
        }
        assertEquals("SHA256SUMS", ReleaseTrust.SUMS_ASSET);
        assertEquals("MESSAGE.txt", ReleaseTrust.MESSAGE_ASSET);
        assertEquals("RELEASE-BIP47-SIGNATURE.txt", ReleaseTrust.SIGNATURE_ASSET);
    }

    @Test
    void messageTxtHasTheDocumentedLinesInTheDocumentedOrder() throws IOException {
        String workflow = text(".github/workflows/release.yaml");
        String[] lines = {
                "\"Ashigaru release attestation\"",
                "\"Repo: github.com/linkinparkrulz/ashigaru-desktop\"",
                "\"Version: ${VERSION}\"",
                "\"Tag: ${GITHUB_REF_NAME}\"",
                "\"Commit: ${GITHUB_SHA}\"",
                "\"SHA256(SHA256SUMS): ${SUMS_HASH}\""};
        int at = workflow.indexOf("Generate MESSAGE.txt");
        assertTrue(at > 0);
        for(String line : lines) {
            int found = workflow.indexOf(line, at);
            assertTrue(found > 0, "MESSAGE.txt line missing or out of order: " + line);
            at = found;
        }
    }

    @Test
    void theSumsFileIsSortedByNameWithBareFileNames() throws IOException {
        String workflow = text(".github/workflows/release.yaml");
        assertTrue(workflow.contains("sort -k2 \"$tmp\" > SHA256SUMS"));
        assertTrue(workflow.contains("printf '%s  %s\\n'"), "two spaces between the hash and the name, as sha256sum writes it");
        assertTrue(workflow.contains("name=${file##*/}"), "names carry no path");
    }

    @Test
    void everyReleaseFileIsAttestedByAPinnedAction() throws IOException {
        String workflow = text(".github/workflows/release.yaml");
        assertTrue(workflow.contains("id-token: write") && workflow.contains("attestations: write"));
        assertTrue(workflow.matches("(?s).*actions/attest-build-provenance@[0-9a-f]{40}.*"), "pinned by commit, like every other action");
        assertTrue(workflow.contains("subject-path: release-assets/**"));
        //The attestation is made before the release is created, from the same files
        assertTrue(workflow.indexOf("name: Attest build provenance") < workflow.indexOf("name: Create draft GitHub release"));
    }

    @Test
    void theSigningIdentityIsTheSameEverywhere() throws IOException {
        String readme = text("README.md");
        String format = text("docs/ReleaseFormat.md");
        String workflow = text(".github/workflows/release.yaml");
        for(String where : new String[] {readme, format, workflow}) {
            assertTrue(where.contains("1K8CDoBYWBuaeAhejLAk5hiACAgbbPnDCJ"));
        }
        assertTrue(readme.contains(ReleaseTrust.RELEASE_SIGNING_PAYMENT_CODE));
        assertTrue(workflow.contains(ReleaseTrust.RELEASE_SIGNING_PAYMENT_CODE));
    }

    @Test
    void theFormatPageNamesTheSameFilesAndFields() throws IOException {
        String format = text("docs/ReleaseFormat.md");
        for(String needle : new String[] {"SHA256SUMS", "MESSAGE.txt", "RELEASE-BIP47-SIGNATURE.txt", "Ashigaru release attestation",
                "Repo: github.com/linkinparkrulz/ashigaru-desktop", "Version:", "Tag: v", "Commit:", "SHA256(SHA256SUMS):", "gh attestation verify"}) {
            assertTrue(format.contains(needle), needle);
        }
    }

    /** The packaging job for every platform, shared by release.yaml, package.yaml and swap-package.yaml */
    private static final String PACKAGING = ".github/workflows/package-platforms.yaml";

    /** The text of one step of a workflow, from its "- name:" to the next step */
    private static String step(String workflow, String name) {
        int at = workflow.indexOf("- name: " + name + "\n");
        assertTrue(at >= 0, "no step named " + name);
        int next = workflow.indexOf("\n      - ", at + 1);
        return workflow.substring(at, next < 0 ? workflow.length() : next);
    }

    @Test
    void theReleaseBuildsBundlesAndAttestsTheSwapEngine() throws IOException {
        String workflow = text(".github/workflows/release.yaml");
        String packaging = text(PACKAGING);
        //The engine is built by the release itself, and the packages wait for it
        assertTrue(workflow.contains("uses: ./.github/workflows/swap-engine.yaml"));
        assertTrue(workflow.matches("(?s).*build:\\s+needs: engine.*"), "the packages need the engine");
        //The packages are built by the shared job, in release mode, with the engine, as the release-* artifacts the release job collects
        String build = workflow.substring(workflow.indexOf("\n  build:\n"), workflow.indexOf("\n  validate-macos:"));
        assertTrue(build.contains("uses: ./" + PACKAGING) && build.contains("release: true") && build.contains("swap_engine: true")
                && build.contains("artifact_prefix: release-"), build);
        assertTrue(packaging.contains("name: ${{ inputs.artifact_prefix }}${{ matrix.artifact-name }}${{ inputs.artifact_suffix }}"));
        for(String target : new String[] {"x86_64-pc-windows-gnu", "x86_64-unknown-linux-gnu", "aarch64-unknown-linux-gnu", "aarch64-apple-darwin", "x86_64-apple-darwin"}) {
            assertTrue(packaging.contains("target: " + target), target);
            assertTrue(text(".github/workflows/swap-engine.yaml").contains("target: " + target), "an engine is built for " + target);
        }
        assertTrue(packaging.contains("name: swap-engine-${{ matrix.target }}"), "engine artifacts are named by target");
        //It is bundled where the app looks, checked inside the app, and its files are release assets like the packages
        assertTrue(step(packaging, "Bundle the swap engine").contains("src/main/resources/${{ matrix.prefix }}"));
        assertTrue(step(packaging, "Check the engine is in the app").contains("if: ${{ inputs.swap_engine }}"));
        assertTrue(step(packaging, "Collect the engine files as release assets").contains("if: ${{ inputs.release }}"));
        assertTrue(step(packaging, "Upload artifacts").contains("${{ inputs.release && 'engine-assets/*' || '' }}"));
        assertTrue(packaging.contains("swap-engine-${{ matrix.target }}-"), "named by platform, since both Mac libraries share a file name");
        assertTrue(step(packaging, "Rename macOS DMG (arm64)").contains("Ashigaru-${VERSION}-aarch64.dmg"));
        assertTrue(step(packaging, "Rename macOS DMG (x64)").contains("Ashigaru-${VERSION}-x86_64.dmg"));
        //The release job takes only the release artifacts, so the raw engine artifacts do not collide as assets
        assertTrue(workflow.contains("pattern: release-*"));
    }

    @Test
    void eachLinuxArchitectureIsBuiltOnItsOwnRunnerAndNamedForIt() throws IOException {
        String packaging = text(PACKAGING);
        //A native build on each: jpackage, the JavaFX jars and the engine are those of the machine that builds them
        assertTrue(packaging.matches("(?s).*- os: ubuntu-22\\.04\n\\s+artifact-name: Linux\n\\s+target: x86_64-unknown-linux-gnu\n\\s+prefix: linux-x86-64\n.*"));
        assertTrue(packaging.matches("(?s).*- os: ubuntu-22\\.04-arm\n\\s+artifact-name: Linux-arm64\n\\s+target: aarch64-unknown-linux-gnu\n\\s+prefix: linux-aarch64\n.*"));
        String engine = text(".github/workflows/swap-engine.yaml");
        assertTrue(engine.matches("(?s).*- target: aarch64-unknown-linux-gnu\n\\s+host: ubuntu-22\\.04-arm\n.*"));
        //The AppImage carries the architecture in its name, which the updater (ReleaseArtifactSelector) and packagers choose it by
        String gradle = text("build.gradle");
        assertTrue(gradle.contains("Ashigaru-${ashigaruTerminalVersion}-${releaseArch}.AppImage"));
        assertTrue(text("docs/ReleaseFormat.md").contains("`Ashigaru-<version>-aarch64.AppImage`"));
        //The release checks run once, not on both Linux runners
        assertTrue(step(packaging, "Check the release workflows").contains("runner.arch == 'X64'"));
    }

    @Test
    void theOtherPackageWorkflowsUseTheSamePackagingWithTheirOwnArtifactNames() throws IOException {
        String pkg = text(".github/workflows/package.yaml");
        assertTrue(pkg.contains("uses: ./" + PACKAGING) && pkg.contains("artifact_prefix: 'Ashigaru Build - '")
                && pkg.contains("artifact_suffix: ${{ inputs.swap_engine && ' (with swaps)' || '' }}") && !pkg.contains("release: true"));
        String swap = text(".github/workflows/swap-package.yaml");
        assertTrue(swap.contains("uses: ./" + PACKAGING) && swap.contains("artifact_prefix: 'Ashigaru Swap Build - '")
                && swap.contains("swap_engine: true") && !swap.contains("release: true"));
        //Only the shared job runs the packaging steps
        for(String file : new String[] {".github/workflows/package.yaml", ".github/workflows/swap-package.yaml", ".github/workflows/release.yaml"}) {
            assertFalse(text(file).contains("gradlew jpackage") || text(file).contains("gradlew.bat jpackage") || text(file).contains("packageAppImage"), file);
        }
    }

    @Test
    void anEngineUpdateStartsOneEngineBuildAndANewSwapBuildReplacesTheOld() throws IOException {
        String update = text(".github/workflows/eigenwallet-update.yaml");
        assertTrue(update.contains("gh workflow run swap-package.yaml --ref"));
        assertFalse(update.contains("gh workflow run swap-engine-pr.yaml"), "the swap build's Linux job runs the same checks");
        //Which holds only while it does
        String engine = text(".github/workflows/swap-engine.yaml");
        for(String name : new String[] {"Test the Electrum certificate check", "Clippy ashigaru-swap", "Audit the dependencies"}) {
            assertFalse(step(engine, name).isEmpty(), name);
        }
        assertTrue(text(".github/workflows/swap-package.yaml").contains("group: swap-build-${{ github.ref }}\n  cancel-in-progress: true"));
    }

    @Test
    void aReleaseIsPackagedWithoutTheGradleCache() throws IOException {
        String packaging = text(PACKAGING);
        int caches = 0;
        for(String step : packaging.split("\n      - name: ")) {
            if(step.contains("uses: actions/cache")) {
                caches++;
                assertTrue(step.contains("!inputs.release"), "this cache step is used in releases: " + step.split("\n")[0]);
            }
        }
        assertEquals(1, caches);
    }

    @Test
    void theGradleCacheIsKeyedOnTheVerifiedDependencies() throws IOException {
        for(String file : new String[] {".github/workflows/test.yaml", PACKAGING, ".github/workflows/security.yaml"}) {
            String step = step(text(file), "Cache Gradle dependencies");
            assertTrue(step.contains("'gradle/verification-metadata.xml'") && step.contains("'gradle/wrapper/gradle-wrapper.properties'"), file);
            assertTrue(step.contains("~/.gradle/caches/modules-2") && !step.contains("~/.gradle/caches\n"), file + ": downloads only, not the whole Gradle home");
        }
    }

    @Test
    void assetNamesAreLimitedToTheCharactersGitHubKeepsBeforeTheSumsAreTaken() throws IOException {
        String workflow = text(".github/workflows/release.yaml");
        String rule = "sed 's/[^A-Za-z0-9._-]/_/g'";
        //The engine files are named safely when collected (libstdc++-6.dll would otherwise be renamed by GitHub and miss its checksum line)
        assertTrue(step(text(PACKAGING), "Collect the engine files as release assets").contains(rule));
        //and every asset is checked again before SHA256SUMS is written
        int sums = workflow.indexOf("- name: Generate SHA256SUMS");
        int rename = workflow.indexOf(rule, sums);
        assertTrue(sums >= 0 && rename > sums && rename < workflow.indexOf("sha256sum \"$file\"", sums), "renamed before the sums are taken");
        assertEquals("swap-engine-x86_64-pc-windows-gnu-libstdc__-6.dll", "swap-engine-x86_64-pc-windows-gnu-libstdc++-6.dll".replaceAll("[^A-Za-z0-9._-]", "_"));
    }

    @Test
    void everyJobThatTakesARunnerHasATimeout() throws IOException {
        for(Path file : workflows()) {
            String workflow = text(file.toString());
            int runners = workflow.split("\n    runs-on:", -1).length - 1;
            int timeouts = workflow.split("\n    timeout-minutes: \\d+", -1).length - 1;
            assertEquals(runners, timeouts, file + ": a job without timeout-minutes can hold a runner for six hours");
        }
    }

    @Test
    void theReleaseOnlyBuildsTheEngineWithLockedDependencies() throws IOException {
        String release = text(".github/workflows/release.yaml");
        String engine = text(".github/workflows/swap-engine.yaml");
        String fetch = text("swap-engine/fetch.sh");
        assertTrue(release.contains("require_lock: true"));
        assertTrue(engine.contains("require_lock:") && engine.contains("Cargo.lock.overlay"));
        assertTrue(engine.contains("steps.lock.outputs.flag"), "the test and build commands carry --locked when the overlay is there");
        assertTrue(engine.contains("name: swap-engine-cargo-lock"), "the resolved lock is kept for review");
        assertTrue(fetch.contains("Cargo.lock.overlay"), "fetch.sh puts the overlay in place");
    }

    @Test
    void everyActionInEveryWorkflowIsPinnedToACommit() throws IOException {
        List<Path> workflows = workflows();
        for(Path file : workflows) {
            for(String line : Files.readAllLines(file)) {
                String trimmed = line.trim().replaceFirst("^- ", "");
                if(trimmed.startsWith("uses: ") && !trimmed.startsWith("uses: ./")) {
                    assertTrue(trimmed.matches("uses: [\\w./-]+@[0-9a-f]{40}( #.*)?"), file.getFileName() + ": " + trimmed + " is not pinned to a commit");
                }
            }
        }
    }

    @Test
    void runnersAndToolsAreFixed() throws IOException {
        for(Path file : workflows()) {
            String workflow = text(file.toString());
            assertFalse(WorkflowRunners.namesLatestRunner(workflow), file + ": a -latest runner changes without notice");
            for(String line : workflow.split("\n")) {
                if(line.contains("cargo install ")) {
                    assertTrue(line.contains("--version ") && line.contains("--locked"), file + ": " + line.trim() + " is not pinned");
                }
            }
        }
    }

    @Test
    void theLatestRunnerCheckSeesEveryWayOfWritingIt() {
        String[] latest = {
                "jobs:\n  a:\n    runs-on: macos-latest\n",
                "jobs:\n  a:\n    runs-on: 'ubuntu-latest'\n",
                "jobs:\n  a:\n    runs-on: \"Windows-Latest\" # mixed case\n",
                "jobs:\n  a:\n    runs-on: [ubuntu-latest]\n",
                "jobs:\n  a:\n    runs-on: [self-hosted, \"ubuntu-latest\"]\n",
                "jobs:\n  a:\n    runs-on:\n      - self-hosted\n      - ubuntu-latest\n",
                "jobs:\n  a:\n    runs-on:\n      group: big\n      labels: ubuntu-latest-xlarge\n",
                "jobs:\n  a:\n    runs-on:\n      labels: [x64, macos-latest]\n",
                "jobs:\n  a:\n    runs-on:\n      labels:\n        - macos-latest-large\n",
                "jobs:\n  a:\n    runs-on: ${{ matrix.platform }}\n    strategy:\n      matrix:\n        platform: [macos-15, ubuntu-latest]\n",
                "jobs:\n  a:\n    runs-on: ${{ matrix.runner }}\n    strategy:\n      matrix:\n        include:\n          - runner: windows-2022\n          - runner: windows-latest\n",
                "jobs:\n  a:\n    runs-on: ${{ matrix.image }}\n    strategy:\n      matrix:\n        image:\n          - macos-15\n          - macos-latest\n",
                "jobs:\n  a:\n    runs-on: [\n      self-hosted,\n      ubuntu-latest\n    ]\n",
                //An alias to an anchor elsewhere, as a scalar and as a block list
                "x-runner: &runner ubuntu-latest\njobs:\n  a:\n    runs-on: *runner\n",
                "x-runners: &runners\n  - self-hosted\n  - macos-latest-xlarge\njobs:\n  a:\n    runs-on: *runners\n",
                //An input to a reusable workflow, which may run on it
                "jobs:\n  a:\n    uses: ./.github/workflows/build.yaml\n    with:\n      os: ubuntu-latest\n",
        };
        for(String workflow : latest) {
            assertTrue(WorkflowRunners.namesLatestRunner(workflow), workflow);
        }
        String[] fixed = {
                "jobs:\n  a:\n    runs-on: macos-15\n",
                "jobs:\n  a:\n    runs-on: [ubuntu-22.04]\n",
                "jobs:\n  a:\n    runs-on: macos-15 # not macos-latest\n",
                "jobs:\n  a:\n    runs-on: my-ubuntu-latest-mirror\n",
                //os: under env: is not a runner, and neither is text in a script
                "env:\n  os: ubuntu-latest\njobs:\n  a:\n    runs-on: ubuntu-22.04\n    env:\n      os: macos-latest\n    steps:\n      - run: |\n          echo runs-on: ubuntu-latest\n      - name: it's fine\n        with:\n          os: windows-latest\n",
                //A matrix value runs-on does not use is not a runner
                "jobs:\n  a:\n    runs-on: ubuntu-22.04\n    strategy:\n      matrix:\n        image: [ubuntu-latest]\n",
                "jobs:\n  a:\n    runs-on: ${{ matrix.os }}\n    strategy:\n      matrix:\n        os: [ubuntu-22.04]\n        tool: [macos-latest]\n",
        };
        for(String workflow : fixed) {
            assertFalse(WorkflowRunners.namesLatestRunner(workflow), workflow);
        }
    }

    @Test
    void theWorkflowReaderFindsTheRunnersOfTheRealWorkflows() throws IOException {
        //Every job of the real workflows names its runner somewhere the reader looks: if it found none, the check above would pass for nothing
        for(Path file : workflows()) {
            String workflow = text(file.toString());
            if(workflow.contains("\n    runs-on:")) {
                assertFalse(WorkflowRunners.runnerValues(workflow).isEmpty(), file.toString());
            }
        }
        assertTrue(WorkflowRunners.runnerValues(text(PACKAGING)).containsAll(List.of("windows-2022", "ubuntu-22.04", "ubuntu-22.04-arm", "macos-15", "macos-15-intel")));
    }

    @Test
    void theEngineCacheKeyChangesWithTheLockTheRustReleaseAndTheCompilerSettings() throws IOException {
        String engine = text(".github/workflows/swap-engine.yaml");
        String key = engine.lines().filter(line -> line.trim().startsWith("key: swap-engine-")).findFirst().orElseThrow();
        assertTrue(key.contains("'swap-engine/Cargo.lock.overlay'") && key.contains("'.github/scripts/swap-engine-build-env.sh'"), key);
        //The Rust release in the key is the one installed
        assertTrue(key.contains("-rust-1.92.0-") && engine.contains("rustup toolchain install 1.92.0 "), key);
        assertFalse(key.contains("'.github/workflows/swap-engine.yaml'"), "an edit elsewhere in the workflow must not throw the Monero build away");
        //The flags are set by the script in the key, not inline
        assertTrue(engine.contains("run: bash .github/scripts/swap-engine-build-env.sh \"${{ matrix.target }}\""));
        //The pull request check restores the same cache: same key for the Linux target
        String pr = text(".github/workflows/swap-engine-pr.yaml");
        String prKey = pr.lines().filter(line -> line.trim().startsWith("key: swap-engine-")).findFirst().orElseThrow();
        assertEquals(key.trim().replace("${{ matrix.target }}", "x86_64-unknown-linux-gnu"), prKey.trim());
    }

    @Test
    void theEngineCacheHoldsOnlyTheMoneroBuild() throws IOException {
        String engine = text(".github/workflows/swap-engine.yaml");
        String step = engine.substring(engine.indexOf("- name: Cache the Monero build"));
        step = step.substring(0, step.indexOf("restore-keys:"));
        assertTrue(step.contains("target/debug/monero-depends") && step.contains("swap-engine/build/ccache"), step);
        //monero-sys's build folder is compiled again whatever is restored, since a checkout gives every source a new time; ccache goes by content
        assertFalse(step.contains("monero-sys-*"), step);
        String ccache = text(".github/scripts/swap-engine-ccache.sh");
        assertTrue(ccache.contains("CCACHE_DIR=$GITHUB_WORKSPACE/swap-engine/build/ccache") && ccache.contains("CCACHE_COMPILERCHECK=content"));
        //The one binary it downloads is checked
        assertTrue(ccache.matches("(?s).*sha256=[0-9a-f]{64}\\n.*") && ccache.contains("shasum -a 256 -c -"));
        //Not in a release, whose engine is compiled from nothing
        assertTrue(step(engine, "Keep compiled C++ between runs (ccache)").contains("if: ${{ !inputs.require_lock }}"));
        assertFalse(step.contains("~/.cargo/registry") || step.matches("(?s).*eigenwallet/target\\s*\\n.*"), "not the whole target folder or the registry: " + step);
    }

    @Test
    void engineAndReleaseUploadsTryTwice() throws IOException {
        for(String file : new String[] {".github/workflows/swap-engine.yaml", PACKAGING}) {
            String workflow = text(file);
            assertTrue(workflow.contains("continue-on-error: true") && workflow.contains("if: steps.upload.outcome == 'failure'")
                    && workflow.contains("overwrite: true"), file);
        }
    }

    /** The commits the release tags name, from git ls-remote (none is an annotated tag) */
    private static final java.util.Map<String, String> ACTION_PINS = java.util.Map.of(
            "actions/checkout", "3d3c42e5aac5ba805825da76410c181273ba90b1",       //v7.0.1
            "actions/cache", "caa296126883cff596d87d8935842f9db880ef25",          //v5.1.0, also cache/restore and cache/save
            "actions/setup-java", "d1374f8ac74474200d16ef8ecee22c7ae7a51880");    //v6.3.0
    private static final String TEMURIN = "'21.0.13+100000002.0.LTS'";

    @Test
    void theActionsAreTheNewReleasesAtTheirTagsCommits() throws IOException {
        java.util.regex.Pattern uses = java.util.regex.Pattern.compile("uses:\\s*(actions/(?:checkout|cache|setup-java))(?:/[a-z]+)?@([0-9a-f]{40})");
        int found = 0;
        for(Path file : workflows()) {
            java.util.regex.Matcher matcher = uses.matcher(text(file.toString()));
            while(matcher.find()) {
                found++;
                assertEquals(ACTION_PINS.get(matcher.group(1)), matcher.group(2), file + ": " + matcher.group());
            }
        }
        assertTrue(found >= 12, "every checkout, cache and setup-java step was seen: " + found);
    }

    @Test
    void everyJdkIsTemurin210131Plus2WithoutCheckLatest() throws IOException {
        int found = 0;
        for(Path file : workflows()) {
            String workflow = text(file.toString());
            for(String step : workflow.split("\n      - ")) {
                if(step.contains("actions/setup-java@")) {
                    found++;
                    assertTrue(step.contains("java-version: " + TEMURIN), file + ": " + step);
                    assertTrue(step.contains("check-latest: false") && !step.contains("check-latest: true"), file + ": " + step);
                    //The checked file of fetch-jdk.sh, not a download through api.adoptium.net, which stopped every build while it was offline
                    assertTrue(step.contains("distribution: jdkfile") && step.contains("jdk-file: ${{ steps.jdk.outputs.file }}"), file + ": " + step);
                    assertTrue(workflow.contains("run: bash .github/scripts/fetch-jdk.sh"), file.toString());
                }
            }
        }
        assertEquals(4, found, "package-platforms (release, package, swap-package), test, security and dependency-verification");
        String fetch = text(".github/scripts/fetch-jdk.sh");
        assertTrue(fetch.contains("release='jdk-21.0.13.1+2'") && fetch.contains("[[ \"$found\" != \"$sha256\" ]]"), fetch);
        assertEquals(5, fetch.split("sha256=[0-9a-f]{64} ;;", -1).length - 1, "a pinned checksum for every release platform");
    }

    @Test
    void moneroIsCompiledOnAllTheRunnersCores() throws IOException {
        assertTrue(text("swap-engine/patches/0011-monero-build-jobs.patch").contains("std::env::var(\"MONERO_BUILD_JOBS\")"));
        assertTrue(text(".github/scripts/swap-engine-build-env.sh").contains("echo \"MONERO_BUILD_JOBS=$jobs\" >> \"$GITHUB_ENV\""));
    }

    @Test
    void theEngineIsBuiltWithExactlyRust1920() throws IOException {
        String engine = text(".github/workflows/swap-engine.yaml");
        assertTrue(engine.contains("rustup toolchain install 1.92.0 "));
        assertTrue(engine.contains("grep -q '^rustc 1\\.92\\.0 '"), "and the build checks that it is the one used");
        assertFalse(engine.contains("toolchain: 1.92"), "an input the action does not have is ignored");
    }

    @Test
    void theEngineBuildKeepsCheckoutPathsOutOfTheCAndCppToo() throws IOException {
        String engine = text(".github/scripts/swap-engine-build-env.sh");
        assertTrue(engine.contains("echo \"CFLAGS_${target}=$cmaps\"") && engine.contains("echo \"CXXFLAGS_${target}=$cmaps\""));
        assertTrue(engine.contains("-ffile-prefix-map=$GITHUB_WORKSPACE=/build"));
        assertFalse(engine.matches("(?s).*\\n\\s*(C|CXX)FLAGS=.*"), "plain CFLAGS would also change how Monero's depends are built");
    }

    @Test
    void theEngineTestsAndBuildShareOneProfileSoNothingIsCompiledTwice() throws IOException {
        String env = text(".github/scripts/swap-engine-build-env.sh");
        String engine = text(".github/workflows/swap-engine.yaml");
        for(String setting : new String[] {"CARGO_PROFILE_RELEASE_STRIP=symbols", "CARGO_PROFILE_RELEASE_LTO=thin", "CARGO_PROFILE_RELEASE_CODEGEN_UNITS=1"}) {
            assertTrue(env.contains("echo \"" + setting + "\" >> \"$GITHUB_ENV\""), setting);
        }
        //Set on one step only, cargo compiles every crate and Monero again for it
        assertFalse(engine.contains("CARGO_PROFILE_"), "the profile belongs in swap-engine-build-env.sh");
        assertTrue(step(engine, "Test ashigaru-swap").contains("cargo test -p ashigaru-swap --target ${{ matrix.target }} --release"));
        assertTrue(step(engine, "Test ashigaru-swap").contains("cargo test -p simple-request --target ${{ matrix.target }} --release"));
    }

    @Test
    void theReleaseRunsTheseChecks() throws IOException {
        String check = step(text(PACKAGING), "Check the release workflows");
        assertTrue(check.contains("./gradlew :test --tests 'com.sparrowwallet.sparrow.net.update.ReleaseFormatTest'"));
        assertTrue(check.contains("inputs.release"));
    }

    @Test
    void swapEnginePullRequestsRunTheRustTestsClippyAndTheAudit() throws IOException {
        String pr = text(".github/workflows/swap-engine-pr.yaml");
        assertTrue(pr.contains("pull_request:\n    paths:\n      - 'swap-engine/**'"));
        assertTrue(pr.contains("rustup toolchain install 1.92.0 ") && pr.contains("grep -q '^rustc 1\\.92\\.0 '"));
        assertTrue(pr.contains("cargo test -p ashigaru-swap --target \"$TARGET\" --release --locked"));
        assertTrue(pr.contains("cargo test -p simple-request --target \"$TARGET\" --release --locked"));
        assertTrue(pr.contains("cargo clippy -p ashigaru-swap --no-deps --all-targets --target \"$TARGET\" --release --locked -- -D warnings"));
        assertTrue(pr.contains("run: bash .github/scripts/swap-engine-build-env.sh \"$TARGET\""));
        assertTrue(pr.contains("swap-engine-audit.sh") && pr.contains("if: ${{ steps.audit.outcome == 'failure' }}"));
        //Pull requests only read the Monero cache
        assertTrue(step(pr, "Keep the Monero build (push to main)").contains("github.event_name == 'push'"));
        assertTrue(step(pr, "Keep the compiled Rust dependencies (push to main)").contains("github.event_name == 'push'"));
        //Two runners share the check: every part named in an "if" is one that runs
        assertTrue(pr.contains("part: [Rust tests, Clippy and audit]\n"));
        assertEquals(6, pr.split("matrix.part == 'Rust tests'", -1).length - 1 + pr.split("matrix.part == 'Clippy and audit'", -1).length - 1);
        for(String name : new String[] {"Test ashigaru-swap", "Test the Electrum certificate check"}) {
            assertTrue(step(pr, name).contains("if: ${{ matrix.part == 'Rust tests' }}"), name);
        }
        for(String name : new String[] {"Install cargo-audit", "Audit the dependencies", "Clippy ashigaru-swap"}) {
            assertTrue(step(pr, name).contains("if: ${{ matrix.part == 'Clippy and audit' }}"), name);
        }
    }

    @Test
    void theEngineAuditFailsOnAdvisoriesThatAreNotAccepted() throws IOException {
        String engine = text(".github/workflows/swap-engine.yaml");
        String audit = step(engine, "Audit the dependencies");
        assertFalse(audit.contains("continue-on-error"), audit);
        assertTrue(audit.contains("swap-engine-audit.sh"));
        assertTrue(text(".github/scripts/swap-engine-audit.sh").contains("cargo-audit-gate.py"));
        //Every accepted advisory names the crate and version it applies to, and says why
        int accepted = 0;
        for(String line : text("swap-engine/audit-ignore.txt").split("\n")) {
            if(!line.isBlank() && !line.startsWith("#")) {
                accepted++;
                assertTrue(line.matches("RUSTSEC-\\d{4}-\\d{4} [\\w-]+ \\d+\\.\\d+\\.\\d+\\S* \\S.{10,}"), line);
            }
        }
        assertTrue(accepted > 0);
    }

    @Test
    void theSecurityToolsAreFixedAndChecked() throws IOException {
        String security = text(".github/workflows/security.yaml");
        assertTrue(security.matches("(?s).*TRIVY_VERSION: \\d+\\.\\d+\\.\\d+\\n\\s+TRIVY_SHA256: [0-9a-f]{64}\\n.*"));
        assertTrue(security.matches("(?s).*SPOTBUGS_VERSION: \\d+\\.\\d+\\.\\d+\\n\\s+SPOTBUGS_SHA256: [0-9a-f]{64}\\n.*"));
        assertEquals(2, security.split("sha256sum -c -", -1).length - 1, "both downloads are checked");
        assertTrue(security.contains("--severity HIGH,CRITICAL") && security.contains("--ignorefile .github/security/trivyignore") && security.contains("--exit-code 1"));
        assertTrue(security.contains("bash .github/scripts/spotbugs.sh check"));
        assertTrue(text(".github/scripts/spotbugs.sh").contains("-excludeBugs \"$baseline\" -exitcode"));
        //Every accepted CVE expires, so it is looked at again
        for(String line : text(".github/security/trivyignore").split("\n")) {
            if(!line.isBlank() && !line.startsWith("#")) {
                assertTrue(line.matches("CVE-\\d{4}-\\d+ exp:\\d{4}-\\d{2}-\\d{2}"), line);
            }
        }
    }

    /** Every workflow file, .yaml and .yml, and at least one: a check that scanned nothing would pass for nothing */
    private static List<Path> workflows() throws IOException {
        try(var files = Files.list(Path.of(".github/workflows"))) {
            List<Path> found = files.filter(f -> f.toString().endsWith(".yaml") || f.toString().endsWith(".yml")).sorted().toList();
            assertFalse(found.isEmpty(), "no workflow files found: run the tests from the project directory");
            return found;
        }
    }

    @Test
    void theReleaseEngineBuildDoesNotUseCaches() throws IOException {
        String engine = text(".github/workflows/swap-engine.yaml");
        //Each step that restores or saves a cache is skipped when the build is a release (require_lock), so a cache cannot change what a release contains
        int caches = 0;
        for(String step : engine.split("\n      - name: ")) {
            if(step.contains("uses: actions/cache")) {
                caches++;
                assertTrue(step.contains("!inputs.require_lock"), "this cache step is used in releases: " + step.split("\n")[0]);
            }
        }
        assertEquals(5, caches);
    }

    @Test
    void anEngineIsReusedOnlyForTheSameInputsAndAfterItsTests() throws IOException {
        String engine = text(".github/workflows/swap-engine.yaml");
        String look = step(engine, "Look for this engine, already built");
        assertTrue(look.contains("hashFiles('swap-engine/**', '.github/workflows/swap-engine.yaml', '.github/scripts/swap-engine-*', '.github/scripts/cargo-audit-gate.py')"), look);
        assertFalse(look.contains("restore-keys"), "only an exact match: " + look);
        //Saved after everything that checks it, and before the upload
        assertTrue(engine.indexOf("- name: Clippy ashigaru-swap") < engine.indexOf("- name: Keep the built engine")
                && engine.indexOf("- name: Build ashigaru-swap") < engine.indexOf("- name: Keep the built engine")
                && engine.indexOf("- name: Keep the built engine") < engine.indexOf("- name: Upload library"));
        //What a reused engine skips, and what it does not: the audit always runs
        for(String name : new String[] {"Test ashigaru-swap", "Build ashigaru-swap", "Cache the Monero build", "Build MinGW gcc (Windows cross-build)"}) {
            assertTrue(step(engine, name).contains("steps.built.outputs.cache-hit != 'true'"), name);
        }
        assertFalse(step(engine, "Audit the dependencies").contains("steps.built"), "advisories change while the engine does not");
    }
}
