#!/usr/bin/env python3
"""Exercise release.yml itself, without secrets, registries or a GitHub runner.

Shell extraction covers this workflow's indentation and literal run blocks only.
Publishing guards, publisher commands and actions, id-token grants and secret
placement are checked on parsed YAML; local composite actions are read from this
repository and their steps checked like the calling job's own; job-level
reusable-workflow calls are refused unless allowlisted and guarded. GitHub
expression evaluation and environment approval remain runner responsibilities.
"""
from copy import deepcopy
import os
from pathlib import Path
import re
import subprocess
import tempfile
import textwrap
import unittest

import yaml


REPO_ROOT = Path(__file__).resolve().parent.parent
WORKFLOW = (REPO_ROOT / '.github/workflows/release.yml').read_text()
UPLOAD_CONDITION = "startsWith(github.ref, 'refs/tags/v') && !inputs.dry_run"

# Job-level `uses:` delegates every step to another workflow file this test does
# not read, so a reusable workflow must carry the publishing guards itself AND sit
# on this allowlist under its exact `uses:` value. Empty today: extend only after
# reading the called file and pinning it (a full commit SHA for remote entries).
REUSABLE_WORKFLOW_ALLOWLIST = ()

# Denylist of known publisher actions; extend it when a new one appears — this is
# not an exhaustive list, and a publisher action outside it is invisible here.
# Verified to exist 2026-10-14 (gh api repos/<name>); create-release is archived
# upstream but still ships in old workflows. No official Gradle publish action
# exists (gradle/actions ships setup-gradle, dependency-submission and
# wrapper-validation only), so that channel is a gradlew publishPlugins run step.
PUBLISHER_ACTIONS = (
    'pypa/gh-action-pypi-publish',
    'softprops/action-gh-release',
    'actions/create-release',
    'ncipollo/release-action',
    'JS-DevTools/npm-publish',
    'docker/build-push-action',
)


def publisher_action(step):
    name = str(step.get('uses') or '').split('@')[0].lower()
    if name not in (action.lower() for action in PUBLISHER_ACTIONS):
        return False
    if name == 'docker/build-push-action':
        with_ = step.get('with')
        push = with_.get('push') if isinstance(with_, dict) else None
        return str(push).lower() == 'true'
    return True


def joined_lines(text):
    # A trailing backslash continues the shell line, and the parsed run string keeps
    # it as a newline; join the pieces so a publisher regex sees one line.
    return re.sub(r'\\\r?\n[ \t]*', ' ', text)


def release_guard_errors(workflow, repo_root=None, reusable_workflows=None):
    repo_root = Path(repo_root) if repo_root is not None else REPO_ROOT
    allowlist = REUSABLE_WORKFLOW_ALLOWLIST if reusable_workflows is None else reusable_workflows
    errors = []
    tag_guard = re.compile(r"startsWith\s*\(\s*github\.ref\s*,\s*['\"]refs/tags/v['\"]\s*\)")
    dry_run_guard = re.compile(r'!\s*inputs\.dry_run\b')
    # Textual denylist of publisher commands; extend it as new shapes appear.
    # npm/pnpm/yarn/sbt tolerate flags between tool and verb; gh api and curl count
    # only when the same line also writes to a releases or uploads URL or a registry
    # host (registry.npmjs.org, upload.pypi.org, central.sonatype.com,
    # plugins.gradle.org): gh api posts with bare -f/-F or --input and writes with
    # PUT/PATCH/DELETE (an explicit GET with -f stays a read); curl uploads with
    # -d/--data*/-T/--upload-file or -X PUT. docker buildx --push, podman push and
    # cargo release publish too.
    publish_commands = re.compile('|'.join((
        r'\bsonaUpload\b',
        r'\b(?:mvn|mvnw)\b[^\n]*\bdeploy\b',
        r'\b(?:gradle|gradlew)\b[^\n]*\bpublishPlugins\b',
        r'\bmill\b[^\n]*\bpublishAll\b',
        r'\bnpm\b[^\n]*\bpublish\b',
        r'\bpnpm\b[^\n]*\bpublish\b',
        r'\byarn\b[^\n]*\bpublish\b',
        r'\btwine\s+upload\b',
        r'\buv\s+publish\b',
        r'\bgh\s+release\s+(?:create|upload|edit)\b',
        r'\bgh\s+api\b(?=[^\n]*\s(?:-X|--method)\s*=?\s*(?:POST|PUT|PATCH|DELETE)\b)'
        r'(?=[^\n]*\b(?:releases|uploads)\b)',
        r'\bgh\s+api\b(?![^\n]*\s(?:-X|--method)\s*=?\s*(?:GET|HEAD)\b)'
        r'(?=[^\n]*\s-{1,2}(?:f|F|input)\b)(?=[^\n]*\b(?:releases|uploads)\b)',
        r'\bcurl\b(?=[^\n]*\s(?:-X|--request)\s*=?\s*(?:POST|PUT)\b'
        r'|\s(?:-d|-T|--data(?:-[a-z]+)?|--upload-file)\b)'
        r'(?=[^\n]*\b(?:registry\.npmjs\.org|upload\.pypi\.org|central\.sonatype\.com|plugins\.gradle\.org)\b)',
        r'\bdocker\s+buildx\b[^\n]*\s--push\b',
        r'\bdocker\s+push\b',
        r'\bpodman\s+push\b',
        r'\bcargo\s+publish\b',
        r'\bcargo\s+release\b',
        r'\bsbt\b[^\n]*\bpublish\b',
        r'\bsbt\b[^\n]*\bci-release\b',
    )))
    # A variable in command position hides the tool from every fixed-string rule
    # above. Heuristic, not a guarantee: flag the line when the variable's own name
    # or the rest of the line carries a publishing word. Generic names with
    # harmless arguments ("$binary" smoke.conf) stay free; "$tool" upload with
    # tool=twine is caught by the upload verb, a nameless alias with neither keyword
    # remains a textual limit.
    variable_command = re.compile(r'^[ \t]*["\']?\$\{?([A-Za-z_]\w*)\}?["\']?')
    publishing_word = re.compile(r'\b(?:publish|upload|release|push)\w*', re.I)

    def guarded(condition):
        condition = str(condition or '')
        return bool(tag_guard.search(condition) and dry_run_guard.search(condition))

    def grants_id_token(permissions):
        if isinstance(permissions, str):
            return permissions.lower() == 'write-all'
        return isinstance(permissions, dict) and str(permissions.get('id-token', '')).lower() == 'write'

    def strings(value):
        if isinstance(value, dict):
            for key, item in value.items():
                yield from strings(key)
                yield from strings(item)
        elif isinstance(value, list):
            for item in value:
                yield from strings(item)
        elif isinstance(value, str):
            yield value

    def references_secrets(value):
        return any(re.search(r'\bsecrets\s*(?:\.|\[)', s) for s in strings(value))

    def local_action_errors(job, calling, uses, source, environment, depth=0):
        # A local composite action runs its steps inside the calling job, so the
        # action.yml from this repository is checked like part of the job: same
        # publisher-command and publisher-action rules, same secrets rule, and a
        # missing or unparseable file is refused instead of assumed harmless.
        label = calling.get('name', 'unnamed step')
        action_file = repo_root / Path(uses) / 'action.yml'
        try:
            resolved = action_file.resolve(strict=True)
            resolved.relative_to(repo_root.resolve())
            document = yaml.safe_load(resolved.read_text())
        except (OSError, ValueError, yaml.YAMLError):
            return [f'{job}/{label}: local action {uses} cannot be read from the repository']
        if not isinstance(document, dict):
            return [f'{job}/{label}: local action {uses} cannot be read from the repository']
        found = []
        if references_secrets(document) and environment != 'release':
            found.append(f'{job}/{label}: local action {uses} references secrets; '
                         'the calling job requires environment: release')
        steps = (document.get('runs') or {}).get('steps') or []
        for index, inner in enumerate(steps):
            inner_label = inner.get('name', f'{label} step {index + 1}')
            inner_uses = str(inner.get('uses') or '')
            guards = guarded(source.get('if')) or guarded(calling.get('if')) or guarded(inner.get('if'))
            if inner_uses.startswith('./'):
                if depth >= 4:
                    found.append(f'{job}/{inner_label}: local actions nest deeper than four levels')
                else:
                    found.extend(local_action_errors(job, inner, inner_uses, source,
                                                     environment, depth + 1))
                continue
            if publish_commands.search(joined_lines(str(inner.get('run', '')))) and not guards:
                found.append(f'{job}/{inner_label}: publishing if must require a version tag and !inputs.dry_run')
            if publisher_action(inner):
                if not guards:
                    found.append(f'{job}/{inner_label}: publishing action if must require a version tag and !inputs.dry_run')
                if environment != 'release':
                    found.append(f'{job}/{inner_label}: publishing action requires environment: release')
        return found

    for key, value in workflow.items():
        if key != 'jobs' and references_secrets(value):
            errors.append(f'{key}: secrets must belong to a job with environment: release')
    id_token_everywhere = grants_id_token(workflow.get('permissions'))
    for name, source in workflow['jobs'].items():
        environment = source.get('environment')
        if isinstance(environment, dict):
            environment = environment.get('name')
        if name in ('central', 'release') and environment != 'release':
            errors.append(f'{name}: requires environment: release')
        if references_secrets(source) and environment != 'release':
            errors.append(f'{name}: secrets require environment: release')
        if name == 'release' and not guarded(source.get('if')):
            errors.append('release: job if must require a version tag and !inputs.dry_run')
        # A publisher needing no secret (trusted publishing via OIDC) bypasses the
        # secrets rule, so the permission itself is pinned: id-token: write belongs
        # only on a job whose own if the release guards protect.
        if (id_token_everywhere or grants_id_token(source.get('permissions'))) \
                and not guarded(source.get('if')):
            errors.append(f'{name}: id-token: write requires a version tag and !inputs.dry_run on the job')
        uses = str(source.get('uses') or '')
        if uses and (uses not in allowlist or not guarded(source.get('if'))
                     or environment != 'release'):
            errors.append(f'{name}: reusable workflow {uses} must be on the allowlist and carry '
                          'the release guards (tag and !inputs.dry_run on the job if, environment: release)')
        if references_secrets(source) or not guarded(source.get('if')):
            # A job that holds secrets or lacks the guards must not hide a publisher
            # behind a variable-held tool name; see the heuristic comment above.
            for item in source.get('steps', []):
                run = joined_lines(str(item.get('run', '')))
                for line in run.splitlines():
                    match = variable_command.match(line)
                    if match and (publishing_word.search(match.group(1))
                                  or publishing_word.search(line[match.end():])):
                        label = item.get('name', 'unnamed step')
                        errors.append(f'{name}/{label}: variable-held tool looks like a '
                                      f'publisher: {line.strip()}')
        for index, item in enumerate(source.get('steps', [])):
            label = item.get('name', f'step {index + 1}')
            uses = str(item.get('uses') or '')
            if uses.startswith('./'):
                errors.extend(local_action_errors(name, item, uses, source, environment))
                continue
            # publishSigned stages locally; sonaUpload sends that staging repository remotely.
            # publishM2, publishLocal, publishToMavenLocal, npm pack and artifact builds
            # are also dry-run work.
            if publish_commands.search(joined_lines(item.get('run', ''))):
                # A job condition gates all its steps, including `gh release create`.
                if not (guarded(source.get('if')) or guarded(item.get('if'))):
                    errors.append(f'{name}/{label}: publishing if must require a version tag and !inputs.dry_run')
            if publisher_action(item):
                # Trusted publishing needs no secret, so the secrets rule cannot
                # pin the job; require the release environment beside the guards.
                if not (guarded(source.get('if')) or guarded(item.get('if'))):
                    errors.append(f'{name}/{label}: publishing action if must require a version tag and !inputs.dry_run')
                if environment != 'release':
                    errors.append(f'{name}/{label}: publishing action requires environment: release')
    return errors


class ReleaseGuardMutationTest(unittest.TestCase):
    def workflow(self):
        return deepcopy(yaml.safe_load(WORKFLOW))

    def publishing_step(self, workflow, title):
        return next(s for s in workflow['jobs']['central']['steps'] if s.get('name') == title)

    def test_workflow_keeps_release_guards(self):
        self.assertEqual(release_guard_errors(self.workflow()), [])

    def test_upload_steps_reject_missing_dry_run_or_tag_guard(self):
        for title in ('Upload, sbt', 'Upload, Maven', 'Upload, Gradle', 'Upload, Mill'):
            for guard in ("startsWith(github.ref, 'refs/tags/v')", '!inputs.dry_run'):
                with self.subTest(step=title, removed=guard):
                    workflow = self.workflow()
                    source = self.publishing_step(workflow, title)
                    source['if'] = source['if'].replace(guard + ' && ', '')
                    self.assertTrue(release_guard_errors(workflow), f'{title} lost {guard}')

    def test_release_job_rejects_missing_dry_run_or_tag_guard(self):
        for guard in ("startsWith(github.ref, 'refs/tags/v')", '!inputs.dry_run'):
            with self.subTest(removed=guard):
                workflow = self.workflow()
                source = workflow['jobs']['release']
                source['if'] = source['if'].replace(guard + ' && ', '')
                self.assertTrue(release_guard_errors(workflow), f'release job lost {guard}')

    def test_release_jobs_require_the_release_environment(self):
        for name in ('central', 'release'):
            for environment in (None, 'other', {'name': 'other'}):
                with self.subTest(job=name, environment=environment):
                    workflow = self.workflow()
                    source = workflow['jobs'][name]
                    if environment is None:
                        source.pop('environment', None)
                    else:
                        source['environment'] = environment
                    self.assertTrue(release_guard_errors(workflow), f'{name} lost release environment')

    def test_environment_mapping_is_supported(self):
        workflow = self.workflow()
        for name in ('central', 'release'):
            workflow['jobs'][name]['environment'] = {'name': 'release'}
        self.assertEqual(release_guard_errors(workflow), [])

    def test_secrets_require_a_release_environment_in_any_job(self):
        for reference in ('${{ secrets.NEW_TOKEN }}', "${{ secrets['NEW_TOKEN'] }}"):
            for location in ('env', 'steps'):
                with self.subTest(reference=reference, location=location):
                    workflow = self.workflow()
                    source = workflow['jobs']['version']
                    if location == 'env':
                        source['env'] = {'TOKEN': reference}
                    else:
                        source['steps'].append({'run': 'echo fixture', 'env': {'TOKEN': reference}})
                    self.assertTrue(release_guard_errors(workflow), 'secret outside release environment')

    def test_new_publish_steps_are_checked_without_names(self):
        for command in ('sbt sonaUpload', './mvnw -Prelease deploy',
                        './gradlew publishPlugins',
                        './mill mill.javalib.SonatypeCentralPublishModule/publishAll',
                        'gh release create v1.2.3',
                        'npm publish cli/.js/target/npm-package',
                        'pnpm publish cli/.js/target/npm-package',
                        'yarn npm publish cli/.js/target/npm-package',
                        'twine upload dist/*',
                        'uv publish --token fixture',
                        'gh release upload v1.2.3 hocon-fmt-linux-x86_64'):
            for condition in (None, '!inputs.dry_run', "startsWith(github.ref, 'refs/tags/v')"):
                with self.subTest(command=command, condition=condition):
                    workflow = self.workflow()
                    source = {'run': command}
                    if condition is not None:
                        source['if'] = condition
                    workflow['jobs']['central']['steps'].append(source)
                    self.assertTrue(release_guard_errors(workflow), f'unguarded new step: {command}')
                    source['if'] = UPLOAD_CONDITION
                    self.assertEqual(release_guard_errors(workflow), [])

    def test_registry_publishers_are_pinned_in_unguarded_jobs(self):
        # A job with no secrets and an unguarded if must still pin a bare registry publisher.
        for command in ('npm publish', 'pnpm publish', 'yarn npm publish',
                        'twine upload dist/*', 'uv publish', 'gh release upload v1.2.3 out'):
            with self.subTest(command=command):
                workflow = self.workflow()
                workflow['jobs']['web']['steps'].append({'run': command})
                self.assertTrue(release_guard_errors(workflow),
                                f'unguarded registry publisher: {command}')

    def test_backslash_continued_publishers_are_flagged(self):
        # A trailing backslash continues the shell line; the parsed run string keeps it
        # as a newline, so a publisher past it must still be matched, in YAML block
        # scalars (`run: |`) as in one-line scalars.
        commands = (
            ('sbt -Dmaven.repo.local=m2 coreJVM/publishSigned', 'sonaUpload'),
            ('./mvnw -B -Prelease', 'deploy'),
            ('./gradlew --no-daemon', 'publishPlugins'),
            ('./mill -k', 'mill.javalib.SonatypeCentralPublishModule/publishAll'),
            ('gh release', 'create v1.2.3 --generate-notes dist/*'),
            ('gh release', 'upload v1.2.3 hocon-fmt-linux-x86_64'),
            ('npm', 'publish cli/.js/target/npm-package'),
            ('pnpm', 'publish cli/.js/target/npm-package'),
            ('yarn npm', 'publish cli/.js/target/npm-package'),
            ('twine', 'upload dist/*'),
            ('uv', 'publish --token fixture'),
        )
        for head, tail in commands:
            with self.subTest(head=head, tail=tail):
                run = yaml.safe_load(f'run: |\n  {head} \\\n    {tail}\n')['run']
                self.assertIn('\\\n', run)
                workflow = self.workflow()
                workflow['jobs']['web']['steps'].append({'run': run})
                self.assertTrue(release_guard_errors(workflow),
                                f'continued publisher missed: {head} \\\n    {tail}')

    def test_publisher_actions_require_the_release_guards(self):
        # A publish reached through `uses:` never touches a run line, so the command
        # list cannot see it. The denylist is extend-on-sight, not exhaustive; every
        # listed action must clear the same tag/dry-run guards as a run step.
        actions = (
            {'uses': 'pypa/gh-action-pypi-publish@release/v1'},
            {'uses': 'softprops/action-gh-release@v2'},
            {'uses': 'actions/create-release@v1'},
            {'uses': 'ncipollo/release-action@v1'},
            {'uses': 'JS-DevTools/npm-publish@v3'},
            {'uses': 'docker/build-push-action@v6', 'with': {'push': True}},
        )
        for action in actions:
            with self.subTest(uses=action['uses']):
                workflow = self.workflow()
                workflow['jobs']['web']['steps'].append(dict(action))
                self.assertTrue(release_guard_errors(workflow),
                                f'unguarded publisher action: {action["uses"]}')

    def test_publisher_action_guards_have_their_shapes(self):
        # build-push-action publishes only with push: true; the allowed shape is a
        # guarded step in a job with the release environment.
        workflow = self.workflow()
        workflow['jobs']['web']['steps'].append(
            {'uses': 'docker/build-push-action@v6', 'with': {'push': False}})
        self.assertEqual(release_guard_errors(workflow), [])
        workflow = self.workflow()
        workflow['jobs']['central']['steps'].append(
            {'uses': 'pypa/gh-action-pypi-publish@release/v1'})
        self.assertTrue(release_guard_errors(workflow), 'guardless publisher step in central')
        workflow['jobs']['central']['steps'][-1]['if'] = UPLOAD_CONDITION
        self.assertEqual(release_guard_errors(workflow), [])
        workflow = self.workflow()
        workflow['jobs']['web']['steps'].append(
            {'uses': 'pypa/gh-action-pypi-publish@release/v1', 'if': UPLOAD_CONDITION})
        self.assertTrue(release_guard_errors(workflow), 'publisher action without the release environment')
        workflow = self.workflow()
        workflow['jobs']['release']['steps'].append({'uses': 'softprops/action-gh-release@v2'})
        self.assertEqual(release_guard_errors(workflow), [])

    def test_more_publisher_forms_are_flagged(self):
        # Flags may sit between the tool and its verb, other verbs publish too
        # (release edit, POST to a releases URL or a registry host, docker push,
        # sbt publish/ci-release, cargo publish).
        for command in ('npm --access public publish',
                        'npm -w cli publish',
                        'pnpm --filter cli publish',
                        'yarn publish',
                        'gh release edit v1.2.3 --draft=false',
                        'gh api --method POST repos/o/r/releases -f tag_name=v1.2.3',
                        'gh api repos/o/r/releases -X POST',
                        'curl -fsS -X POST https://registry.npmjs.org/-/user/token',
                        'curl --request POST https://upload.pypi.org/legacy/ -u user:token',
                        'curl -X POST https://central.sonatype.com/api/v1/publisher/upload',
                        'curl -X POST https://plugins.gradle.org/m2/eu/ww86/1.2.3',
                        'docker push eu.ww86/hocon-fmt:1.2.3',
                        'cargo publish --allow-dirty',
                        'sbt +publish',
                        'sbt ci-release'):
            with self.subTest(command=command):
                workflow = self.workflow()
                workflow['jobs']['web']['steps'].append({'run': command})
                self.assertTrue(release_guard_errors(workflow),
                                f'unguarded publisher form: {command}')

    reusable_uses = ('./.github/workflows/x.yml',
                     'org/repo/.github/workflows/x.yml@0123456789abcdef0123456789abcdef01234567')

    def test_reusable_workflow_jobs_need_allowlist_and_guards(self):
        # A job-level `uses` runs another file's steps, which this checker never
        # sees (the job itself has no steps), so the call must sit on an explicit
        # allowlist by its exact value and clear the same guards as a publishing
        # job: the tag and !inputs.dry_run conditions and the release environment.
        for uses in self.reusable_uses:
            with self.subTest(uses=uses):
                workflow = self.workflow()
                workflow['jobs']['web']['uses'] = uses
                self.assertTrue(release_guard_errors(workflow),
                                f'unguarded reusable workflow: {uses}')
                workflow['jobs']['web']['if'] = UPLOAD_CONDITION
                workflow['jobs']['web']['environment'] = 'release'
                self.assertTrue(release_guard_errors(workflow),
                                f'guarded reusable workflow off the allowlist: {uses}')
                self.assertEqual(release_guard_errors(workflow, reusable_workflows=(uses,)), [],
                                 f'allowlisted and guarded reusable workflow: {uses}')
                workflow['jobs']['web']['if'] = "startsWith(github.ref, 'refs/tags/v')"
                self.assertTrue(release_guard_errors(workflow, reusable_workflows=(uses,)),
                                f'{uses} lost the dry-run guard')
                workflow['jobs']['web']['if'] = UPLOAD_CONDITION
                del workflow['jobs']['web']['environment']
                self.assertTrue(release_guard_errors(workflow, reusable_workflows=(uses,)),
                                f'{uses} lost the release environment')

    @staticmethod
    def local_action(root, body, name='publish'):
        directory = Path(root) / '.github' / 'actions' / name
        directory.mkdir(parents=True)
        (directory / 'action.yml').write_text(body)
        return Path(root)

    def test_local_composite_action_commands_get_the_step_checks(self):
        # The action file ships in this repository, and its run steps execute inside
        # the calling job, so the same publisher-command checks apply to them; an
        # action the repository does not ship is refused outright.
        body = textwrap.dedent('''\
            name: 'publish'
            runs:
              using: composite
              steps:
                - run: npm publish cli/.js/target/npm-package
                  shell: bash
        ''')
        with tempfile.TemporaryDirectory() as tmp:
            root = self.local_action(tmp, body)
            workflow = self.workflow()
            workflow['jobs']['web']['steps'].append({'uses': './.github/actions/publish'})
            self.assertTrue(release_guard_errors(workflow, repo_root=root),
                            'unguarded publisher inside a local composite action')
            workflow['jobs']['web']['steps'][-1]['if'] = UPLOAD_CONDITION
            self.assertEqual(release_guard_errors(workflow, repo_root=root), [])
            workflow['jobs']['web']['steps'][-1]['if'] = "startsWith(github.ref, 'refs/tags/v')"
            self.assertTrue(release_guard_errors(workflow, repo_root=root),
                            'only the tag guard on the calling step')
            workflow = self.workflow()
            workflow['jobs']['release']['steps'].append({'uses': './.github/actions/publish'})
            self.assertEqual(release_guard_errors(workflow, repo_root=root), [],
                             'the release job guards must cover the action it calls')

    def test_local_composite_action_secrets_need_the_release_environment(self):
        # Secrets referenced inside the action flow from the calling job, so the
        # same release-environment rule applies to them.
        body = textwrap.dedent('''\
            name: 'upload'
            runs:
              using: composite
              steps:
                - run: echo fixture
                  shell: bash
                  env:
                    TOKEN: ${{ secrets.NPM_TOKEN }}
        ''')
        with tempfile.TemporaryDirectory() as tmp:
            root = self.local_action(tmp, body)
            workflow = self.workflow()
            workflow['jobs']['web']['steps'].append({'uses': './.github/actions/publish'})
            self.assertTrue(release_guard_errors(workflow, repo_root=root),
                            'secrets inside a local action outside the release environment')
            workflow['jobs']['web']['environment'] = 'release'
            self.assertEqual(release_guard_errors(workflow, repo_root=root), [])

    def test_nested_local_actions_are_followed(self):
        outer = textwrap.dedent('''\
            name: 'outer'
            runs:
              using: composite
              steps:
                - uses: ./.github/actions/inner
                  shell: bash
        ''')
        inner = textwrap.dedent('''\
            name: 'inner'
            runs:
              using: composite
              steps:
                - run: sbt ci-release
                  shell: bash
        ''')
        with tempfile.TemporaryDirectory() as tmp:
            root = self.local_action(tmp, outer, name='outer')
            self.local_action(root, inner, name='inner')
            workflow = self.workflow()
            workflow['jobs']['web']['steps'].append({'uses': './.github/actions/outer'})
            self.assertTrue(release_guard_errors(workflow, repo_root=root),
                            'publisher inside a nested local action')

    def test_local_actions_must_exist_in_the_repository(self):
        # A missing or unparseable local action could hide anything; refuse it
        # instead of assuming it harmless.
        for job in ('web', 'release'):
            with self.subTest(job=job):
                workflow = self.workflow()
                workflow['jobs'][job]['steps'].append({'uses': './.github/actions/publish'})
                with tempfile.TemporaryDirectory() as tmp:
                    self.assertTrue(release_guard_errors(workflow, repo_root=Path(tmp)),
                                    f'{job} may call a local action the repository does not ship')

    def test_variable_held_publishers_are_flagged_in_exposed_jobs(self):
        # A variable in command position hides the tool from every fixed-string
        # rule. Heuristic: flag it when the variable's own name or the rest of the
        # line carries a publishing word (publish/upload/release/push), in a job
        # that holds secrets or lacks the release guards. Generic names with
        # harmless arguments stay free (tested below).
        scripts = (
            'CMD=npm\n$CMD publish cli/.js/target/npm-package',
            'tool=twine\n"$tool" upload dist/*',
            'publish_tool=twine\n"$publish_tool" --version',
            '${release_tool} --dry-run',
        )
        for script in scripts:
            with self.subTest(script=script):
                workflow = self.workflow()
                workflow['jobs']['web']['steps'].append({'run': script})
                self.assertTrue(release_guard_errors(workflow),
                                f'variable-held publisher: {script!r}')
        workflow = self.workflow()
        workflow['jobs']['central']['steps'].append({'run': scripts[0]})
        self.assertTrue(release_guard_errors(workflow),
                        'variable-held publisher in the secrets job')
        workflow = self.workflow()
        workflow['jobs']['web']['if'] = UPLOAD_CONDITION
        workflow['jobs']['web']['steps'].append({'run': scripts[0]})
        self.assertEqual(release_guard_errors(workflow), [])

    def test_variable_held_tools_off_the_publisher_topic_stay_free(self):
        workflow = self.workflow()
        workflow['jobs']['native']['steps'].append(
            {'name': 'Smoke test', 'run': 'binary=./hocon-fmt\n"$binary" smoke.conf'})
        self.assertEqual(release_guard_errors(workflow), [])

    def test_upload_shapes_of_api_and_registry_clients_are_flagged(self):
        # gh api writes with PUT/PATCH/DELETE and posts with bare -f/-F or --input;
        # curl uploads with -d/--data*/-T/--upload-file or -X PUT; buildx --push,
        # podman push and cargo release publish too.
        for command in (
            'gh api -f tag_name=v1.2.3 repos/o/r/releases',
            'gh api repos/o/r/releases -F draft=false',
            'gh api --input payload.json repos/o/r/releases',
            'gh api -X PATCH repos/o/r/releases/12 -f body=notes',
            'gh api -X DELETE repos/o/r/releases/assets/12',
            'gh api -X PUT https://uploads.github.com/repos/o/r/releases/12/assets?name=x --input hocon-fmt.zip',
            'curl -d \'{"token":"fixture"}\' https://registry.npmjs.org/-/user/token',
            'curl --data-binary @token https://registry.npmjs.org/-/user/token',
            'curl -T hocon-fmt-1.2.3.zip https://central.sonatype.com/api/v1/publisher/upload',
            'curl --upload-file dist.tgz https://plugins.gradle.org/m2/eu/ww86/1.2.3',
            'curl -X PUT https://upload.pypi.org/legacy/ -u user:token',
            'docker buildx build --push -t eu.ww86/hocon-fmt:1.2.3 .',
            'podman push eu.ww86/hocon-fmt:1.2.3',
            'cargo release 1.2.3',
        ):
            with self.subTest(command=command):
                workflow = self.workflow()
                workflow['jobs']['web']['steps'].append({'run': command})
                self.assertTrue(release_guard_errors(workflow),
                                f'unguarded upload shape: {command}')

    def test_reads_and_non_registry_posts_stay_free(self):
        for command in ('curl -fsSL https://registry.npmjs.org/hocon-fmt',
                        'curl -X POST https://example.invalid/upload',
                        'gh api repos/o/r/releases',
                        'gh api -X GET repos/o/r/releases -f per_page=100',
                        'docker buildx build -t eu.ww86/hocon-fmt:1.2.3 .',
                        'podman build -t eu.ww86/hocon-fmt:1.2.3 .',
                        'cargo build --release',
                        'sbt publishLocal'):
            with self.subTest(command=command):
                workflow = self.workflow()
                workflow['jobs']['web']['steps'].append({'run': command})
                self.assertEqual(release_guard_errors(workflow), [])

    def test_id_token_write_stays_on_guarded_jobs(self):
        # A publisher needing no secret (trusted publishing via OIDC) bypasses the
        # secrets rule, so its permission is the thing to pin: id-token: write
        # belongs only on the job the release guards protect.
        workflow = self.workflow()
        workflow['jobs']['version']['permissions'] = {'id-token': 'write'}
        self.assertTrue(release_guard_errors(workflow), 'unguarded job with id-token: write')
        workflow['jobs']['release']['permissions']['id-token'] = 'write'
        self.assertTrue(release_guard_errors(workflow), 'unguarded job still grants the token')
        workflow['jobs']['version']['permissions'] = {'id-token': 'read'}
        self.assertEqual(release_guard_errors(workflow), [])

    def test_new_jobs_and_global_secrets_are_checked(self):
        workflow = self.workflow()
        workflow['jobs']['new-channel'] = {'steps': [{'run': 'gh release create v1.2.3'}]}
        self.assertTrue(release_guard_errors(workflow))
        workflow['jobs']['new-channel']['if'] = UPLOAD_CONDITION
        self.assertEqual(release_guard_errors(workflow), [])
        workflow['jobs']['new-channel']['env'] = {'TOKEN': '${{ secrets.TOKEN }}'}
        self.assertTrue(release_guard_errors(workflow))
        workflow['jobs']['new-channel']['environment'] = 'release'
        self.assertEqual(release_guard_errors(workflow), [])
        workflow['env'] = {'TOKEN': '${{ secrets.TOKEN }}'}
        self.assertTrue(release_guard_errors(workflow))

    def test_local_staging_and_job_guarded_release_are_allowed(self):
        workflow = self.workflow()
        workflow['jobs']['central']['steps'].append({'run': 'sbt coreJVM/publishSigned'})
        workflow['jobs']['release']['steps'].append({'run': 'gh release create v1.2.3'})
        self.assertEqual(release_guard_errors(workflow), [])


def job(name):
    match = re.search(rf'^  {name}:\n(.*?)(?=^  [\w-]+:|\Z)', WORKFLOW, re.M | re.S)
    if match is None:
        raise AssertionError(f'missing job: {name}')
    return match.group(1)


def steps(name):
    return re.findall(r'^      - .*?(?=^      - |\Z)', job(name), re.M | re.S)


def step(name, title):
    matches = [s for s in steps(name) if s.startswith(f'      - name: {title}\n')]
    if len(matches) != 1:
        raise AssertionError(f'expected one {name} step named {title}, got {len(matches)}')
    return matches[0]


def shell(source):
    match = re.search(r'^        run: \|\n((?:^          .*\n|^\n)+)', source, re.M)
    if match:
        return textwrap.dedent(match.group(1))
    match = re.search(r'^        run: (.+)$', source, re.M)
    if match:
        return match.group(1)
    raise AssertionError('missing run shell')


def run_shell(source, directory, **env):
    return subprocess.run(
        ['bash', '--noprofile', '--norc', '-e', '-o', 'pipefail', '-c', shell(source)],
        cwd=directory, env={**os.environ, **env}, text=True, capture_output=True,
    )


def git(directory, *args):
    return subprocess.check_output(['git', '-C', str(directory), *args], text=True,
                                   stderr=subprocess.STDOUT).strip()


class ReleaseWorkflowTest(unittest.TestCase):
    def ancestry(self, scenario):
        source = step('version', "Tag is on main's history")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            origin, tree = root / 'origin.git', root / 'tree'
            git(root, 'init', '--bare', str(origin))
            git(root, 'init', '-b', 'main', str(tree))
            git(tree, 'config', 'user.name', 'Release fixture')
            git(tree, 'config', 'user.email', 'fixture@example.invalid')
            git(tree, 'commit', '--allow-empty', '-m', 'base')
            base = git(tree, 'rev-parse', 'HEAD')
            git(tree, 'tag', '-a', 'v1.2.3', '-m', 'annotated historical tag')
            annotated = git(tree, 'rev-parse', 'v1.2.3')
            git(tree, 'commit', '--allow-empty', '-m', 'main advances')
            main = git(tree, 'rev-parse', 'HEAD')
            git(tree, 'remote', 'add', 'origin', str(origin))
            git(tree, 'push', 'origin', 'main')
            git(tree, 'switch', '-c', 'topic', base)
            git(tree, 'commit', '--allow-empty', '-m', 'unmerged topic')
            topic = git(tree, 'rev-parse', 'HEAD')
            target = {'current': main, 'historical': annotated, 'topic': topic,
                      'fetch-failure': main, 'branch': topic}[scenario]
            # A stale origin/main must be refreshed, and an unavailable origin must fail closed.
            git(tree, 'update-ref', 'refs/remotes/origin/main', base)
            if scenario == 'fetch-failure':
                git(tree, 'remote', 'set-url', 'origin', str(root / 'missing.git'))
            result = run_shell(source, tree, GITHUB_SHA=target,
                               GITHUB_REF='refs/heads/topic' if scenario == 'branch'
                               else 'refs/tags/v1.2.3')
            print(f'ancestry {scenario}: exit {result.returncode}; '
                  f'{result.stdout.strip()} {result.stderr.strip()}', flush=True)
            return result

    def test_ancestry_wiring(self):
        checkout = next(s for s in steps('version') if 'uses: actions/checkout@' in s)
        self.assertIn('fetch-depth: 0', checkout)
        self.assertIn('needs: [version, tests]', job('central'))

    def test_guards_cannot_be_skipped_or_ignored(self):
        for name, title in (('version', "Tag is on main's history"),
                            ('central', 'Preflight')):
            source = step(name, title)
            for key in ('if', 'continue-on-error'):
                with self.subTest(job=name, key=key):
                    self.assertNotRegex(source, re.compile(rf'^        {key}:', re.M))
            ordered = steps(name)
            # Local publishing is preparation; registry/artifact upload steps must follow guards.
            for upload in ordered:
                if re.search(r'^      - name: Upload,|uses: actions/upload-artifact@', upload, re.M):
                    self.assertLess(ordered.index(source), ordered.index(upload))

    def test_branch_dry_run_skips_tag_ancestry(self):
        self.assertEqual(self.ancestry('branch').returncode, 0)

    def test_current_main_tag_passes(self):
        self.assertEqual(self.ancestry('current').returncode, 0)

    def test_historical_annotated_tag_passes(self):
        self.assertEqual(self.ancestry('historical').returncode, 0)

    def test_unmerged_tag_fails(self):
        result = self.ancestry('topic')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('::error::', result.stdout)

    def test_failed_main_fetch_fails(self):
        self.assertNotEqual(self.ancestry('fetch-failure').returncode, 0)

    targets = ('core', 'sbt-plugin', 'maven-plugin', 'gradle-plugin',
               'mill-plugin', 'native', 'npm', 'pypi')
    default_targets = 'core,sbt-plugin,maven-plugin'
    credentials = ('SONATYPE_USERNAME', 'SONATYPE_PASSWORD', 'PGP_SECRET',
                   'PGP_PASSPHRASE', 'GRADLE_PUBLISH_KEY', 'GRADLE_PUBLISH_SECRET', 'GH_TOKEN')

    def selection(self, event='push', variable='', selected=()):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            output, summary = root / 'output', root / 'summary'
            output.touch()
            summary.touch()
            env = {f'INPUT_{t.upper().replace("-", "_")}': str(t in selected).lower()
                   for t in self.targets}
            result = run_shell(step('version', 'Select targets'), root, **env,
                               GITHUB_EVENT_NAME=event, RELEASE_TARGETS=variable,
                               GITHUB_OUTPUT=str(output), GITHUB_STEP_SUMMARY=str(summary))
            return result, output.read_text(), summary.read_text()

    def test_tag_selection_default_and_subsets(self):
        for variable, expected in (('', self.default_targets), ('native', 'native'),
                                   (' maven-plugin,core,core ', 'core,maven-plugin'),
                                   ('npm,pypi', 'npm,pypi')):
            with self.subTest(variable=variable):
                result, output, summary = self.selection(variable=variable)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn(f'selected={expected}\n', output)
                self.assertIn(expected, summary)

    def test_dispatch_selection_ignores_repository_variable(self):
        for selected in (('core',), ('native', 'gradle-plugin'), tuple(self.default_targets.split(','))):
            with self.subTest(selected=selected):
                result, output, _ = self.selection('workflow_dispatch', 'unknown', selected)
                self.assertEqual(result.returncode, 0, result.stderr)
                expected = ','.join(t for t in self.targets if t in selected)
                self.assertIn(f'selected={expected}\n', output)

    def test_selection_unknown_names_fail(self):
        for variable in ('banana', 'core,banana', 'CORE', 'core;echo unsafe'):
            with self.subTest(variable=variable):
                result, output, _ = self.selection(variable=variable)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('Unknown release target', result.stdout)
                self.assertNotIn('selected=', output)

    def test_selection_empty_fails(self):
        for event, variable in (('push', ' '), ('push', ','), ('push', 'core,'),
                                ('workflow_dispatch', '')):
            with self.subTest(event=event, variable=variable):
                result, output, _ = self.selection(event, variable)
                self.assertNotEqual(result.returncode, 0)
                self.assertNotIn('selected=', output)

    def test_selection_wiring_and_defaults(self):
        source = step('version', 'Select targets')
        self.assertIn('RELEASE_TARGETS: ${{ vars.RELEASE_TARGETS }}', source)
        self.assertIn('selected: ${{ steps.targets.outputs.selected }}', job('version'))
        self.assertNotIn('secrets.', job('version'))
        self.assertLess(steps('version').index(source), 1)
        for target in self.targets:
            default = 'true' if target in self.default_targets.split(',') else 'false'
            self.assertRegex(WORKFLOW, rf'      {target}:\n        description: [^\n]+\n'
                                      rf'        type: boolean\n        default: {default}')
            expression = f'inputs.{target}' if '-' not in target else f"inputs['{target}']"
            name = target.upper().replace('-', '_')
            self.assertIn(f'INPUT_{name}: ${{{{ {expression} }}}}', source)
        self.assertRegex(WORKFLOW, r'dry_run:\n(?:.*\n)*?        default: true')

    def preflight(self, selected, upload='true', missing=(), central=False):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            summary, marker, calls = root / 'summary', root / 'uploads', root / 'curl-calls'
            summary.touch()
            stub = root / 'curl'
            stub.write_text('#!/bin/bash\necho "$*" >> "$CURL_CALLS"\n'
                            'if [[ "$*" == *"$MISSING_ARTIFACT"* ]] && [ -n "$MISSING_ARTIFACT" ]; then exit 22; fi\n'
                            'exit "$CENTRAL_EXIT"\n')
            stub.chmod(0o755)
            env = {c: '' if c in missing else 'fixture' for c in self.credentials}
            result = run_shell(step('central', 'Preflight'), root, **env,
                               SELECTED_TARGETS=selected, CAN_UPLOAD=upload, VERSION='1.2.3',
                               PATH=f'{root}:{os.environ["PATH"]}', CENTRAL_EXIT='0' if central else '22',
                               CURL_CALLS=str(calls), MISSING_ARTIFACT='hocon-fmt-java-api' if central == 'api-missing' else '',
                               GITHUB_STEP_SUMMARY=str(summary))
            # A failing guard must stop the runner before the first registry upload.
            if result.returncode == 0 and upload == 'true' and 'core' in selected.split(','):
                sbt = root / 'sbt'
                sbt.write_text('#!/bin/bash\necho "$*" >> "$UPLOAD_MARKER"\n')
                sbt.chmod(0o755)
                run = run_shell(step('central', 'Upload, sbt'), root,
                                SELECTED_TARGETS=selected, PATH=f'{root}:{os.environ["PATH"]}',
                                MAVEN_REPO_LOCAL=str(root / 'm2'), UPLOAD_MARKER=str(marker),
                                GITHUB_STEP_SUMMARY=str(summary))
                self.assertEqual(run.returncode, 0, run.stderr)
            print(f'preflight selected={selected} upload={upload} missing={missing}: '
                  f'exit {result.returncode}; {result.stdout.strip()}; upload={marker.exists()}', flush=True)
            return result, summary.read_text(), marker.exists(), calls.read_text() if calls.exists() else ''

    def test_selected_missing_credentials_fail_before_upload(self):
        for target in ('core', 'sbt-plugin', 'maven-plugin', 'gradle-plugin', 'native'):
            required = ('GH_TOKEN',) if target == 'native' else self.credentials[:4]
            if target == 'gradle-plugin':
                required = ('PGP_SECRET', 'PGP_PASSPHRASE', 'GRADLE_PUBLISH_KEY', 'GRADLE_PUBLISH_SECRET')
            for credential in required:
                with self.subTest(target=target, credential=credential):
                    selected = target if target == 'core' else f'core,{target}'
                    result, summary, uploaded, _ = self.preflight(selected, missing=(credential,))
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(credential, result.stdout)
                    self.assertIn('::error::', result.stdout)
                    self.assertIn(credential, summary)
                    self.assertFalse(uploaded)

    def test_unavailable_targets_fail_before_upload(self):
        for target in ('mill-plugin', 'npm', 'pypi'):
            with self.subTest(target=target):
                result, summary, uploaded, _ = self.preflight(f'core,{target}')
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(target, result.stdout)
                self.assertIn('not enabled', summary)
                self.assertFalse(uploaded)

    def test_not_selected_needs_no_credentials(self):
        for selected, needed in (('native', ('GH_TOKEN',)),
                                  ('core', self.credentials[:4]),
                                  ('gradle-plugin', ('PGP_SECRET', 'PGP_PASSPHRASE',
                                                     'GRADLE_PUBLISH_KEY', 'GRADLE_PUBLISH_SECRET'))):
            with self.subTest(selected=selected):
                result, _, _, _ = self.preflight(selected,
                                                missing=tuple(c for c in self.credentials if c not in needed),
                                                central=True)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_plugins_require_core_or_visible_central_artifacts(self):
        for target in ('sbt-plugin', 'maven-plugin', 'gradle-plugin'):
            with self.subTest(target=target):
                result, _, uploaded, calls = self.preflight(target)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('select core', result.stdout)
                self.assertIn('1.2.3', result.stdout)
                self.assertFalse(uploaded)
                self.assertIn('https://repo.maven.apache.org/maven2/eu/ww86/', calls)
                result, _, _, calls = self.preflight(target, central=True)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertIn('hocon-fmt-core_3/1.2.3/hocon-fmt-core_3-1.2.3.pom', calls)
                self.assertIn('hocon-fmt-java-api/1.2.3/hocon-fmt-java-api-1.2.3.pom', calls)
                result, _, _, calls = self.preflight(f'core,{target}')
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(calls, '')

    def test_plugins_reject_missing_java_api_even_when_core_visible(self):
        result, _, uploaded, calls = self.preflight('maven-plugin', central='api-missing')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('hocon-fmt-java-api 1.2.3', result.stdout)
        self.assertIn('hocon-fmt-core_3', calls)
        self.assertIn('hocon-fmt-java-api', calls)
        self.assertFalse(uploaded)

    def test_dry_run_reports_dependency_and_needs_no_upload_credentials(self):
        result, summary, uploaded, calls = self.preflight('gradle-plugin', 'false',
                                                        ('SONATYPE_USERNAME', 'SONATYPE_PASSWORD',
                                                         'GRADLE_PUBLISH_KEY', 'GRADLE_PUBLISH_SECRET'))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('Dry run:', summary)
        self.assertFalse(uploaded)
        self.assertEqual(calls, '')

    def test_dry_run_still_requires_signing_credentials(self):
        result, _, uploaded, _ = self.preflight('core', 'false', ('PGP_SECRET',))
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(uploaded)

    def test_preflight_wiring_and_order(self):
        preflight = step('central', 'Preflight')
        self.assertIn(f'CAN_UPLOAD: ${{{{ {UPLOAD_CONDITION} }}}}', job('central'))
        self.assertIn('SELECTED_TARGETS: ${{ needs.version.outputs.selected }}', job('central'))
        for credential in self.credentials:
            expression = 'github.token' if credential == 'GH_TOKEN' else f'secrets.{credential}'
            self.assertIn(f'{credential}: ${{{{ {expression} }}}}', preflight)
        ordered = steps('central')
        self.assertLess(ordered.index(preflight), ordered.index(step('central', 'Import the signing key')))
        for title in ('Upload, sbt', 'Upload, Maven', 'Upload, Gradle', 'Upload, Mill'):
            self.assertLess(ordered.index(preflight), ordered.index(step('central', title)))
        for name in ('native', 'npm', 'web'):
            self.assertIn('needs: [version, central, tests]', job(name))
        self.assertIn('needs: [version, native, web, central, tests]', job('release'))

    def test_publishing_jobs_wait_for_the_test_job(self):
        # A red suite must stop every channel: each publishing job needs the
        # test job directly, and the test job runs the CI suite (`sbt test`,
        # with CI's heap) without secrets or a swallowed failure.
        jobs = yaml.safe_load(WORKFLOW)['jobs']
        self.assertIn('tests', jobs)
        # Every other job, so that one added later cannot publish past a red suite.
        gated = [name for name in jobs if name not in ('version', 'tests')]
        self.assertLessEqual({'central', 'native', 'npm', 'web', 'release'}, set(gated))
        for name in gated:
            with self.subTest(job=name):
                needs = jobs[name].get('needs', [])
                if isinstance(needs, str):
                    needs = [needs]
                self.assertIn('tests', needs)
                # Any status function in `if` replaces the implicit success().
                condition = str(jobs[name].get('if', ''))
                self.assertNotRegex(condition, r'(?i)\b(always|success|failure|cancelled)\s*\(')
        # The jobs that run before the suite is green get no write grant, however spelled.
        for name in ('version', 'tests'):
            self.assertNotIn('write', str(jobs[name].get('permissions', '')))
        # A skipped job or step would report success without testing.
        self.assertNotIn('if', jobs['tests'])
        for step_ in jobs['tests'].get('steps', []):
            self.assertNotIn('if', step_)
        source = job('tests')
        runs = [s.get('run', '') for s in jobs['tests'].get('steps', [])]
        self.assertIn('sbt test', runs)
        self.assertIn('SBT_OPTS: -Xmx4g', source)
        self.assertNotIn('secrets.', source)
        self.assertNotIn('continue-on-error', source)

    def test_sbt_upload_selection_shell(self):
        for selected, expected in (('core', ('coreJVM', 'catsJVM', 'cliJVM', 'javaApi')),
                                   ('sbt-plugin', ('sbtPlugin',)),
                                   ('core,sbt-plugin', ('coreJVM', 'catsJVM', 'cliJVM', 'javaApi', 'sbtPlugin'))):
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                stub = root / 'sbt'
                stub.write_text('#!/bin/bash\nprintf "%s\\n" "$@"\n')
                stub.chmod(0o755)
                for title, task in (('Signing check, sbt', 'publishSigned'), ('Upload, sbt', 'publishSigned')):
                    result = run_shell(step('central', title), root, SELECTED_TARGETS=selected,
                                       PATH=f'{root}:{os.environ["PATH"]}', MAVEN_REPO_LOCAL=str(root / 'm2'),
                                       GITHUB_STEP_SUMMARY=str(root / 'summary'))
                    self.assertEqual(result.returncode, 0, result.stderr)
                    actual = re.findall(r'([A-Za-z]+)/(?:publishSigned)', result.stdout)
                    self.assertEqual(actual, list(expected))
                    self.assertEqual('sonaUpload' in result.stdout, title == 'Upload, sbt')

    def test_target_conditions_use_one_selection_output(self):
        self.assertEqual(WORKFLOW.count('vars.RELEASE_TARGETS'), 1)
        for name in ('native', 'npm', 'web', 'release'):
            self.assertIn('needs.version.outputs.selected', job(name))
        for title, target in (('Signing check, Maven', 'maven-plugin'),
                              ('Build and sign, Gradle', 'gradle-plugin'),
                              ('Upload, Maven', 'maven-plugin'), ('Upload, Gradle', 'gradle-plugin')):
            source = step('central', title)
            self.assertIn('needs.version.outputs.selected', source)
            self.assertIn(f"'{target}'", source)
        self.assertIn('if: false &&', step('central', 'Upload, Mill'))

    def test_summary_reports_selection_skips_dry_runs_and_uploads(self):
        result, summary, _, _ = self.preflight('core', 'false')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('core | dry run', summary)
        for target in self.targets[1:]:
            self.assertIn(f'{target} | skipped (not selected)', summary)
        for title in ('Upload, sbt', 'Upload, Maven', 'Upload, Gradle'):
            self.assertIn('uploaded', shell(step('central', title)))
        self.assertIn('native | uploaded', shell(step('release', 'Attach to the release')))

    def test_obsolete_wave_variable_is_removed_everywhere(self):
        root = Path(__file__).resolve().parent.parent
        files = subprocess.check_output(['git', '-C', str(root), 'ls-files'], text=True).splitlines()
        obsolete = 'RELEASE_' + 'WAVE'
        matches = [name for name in files if obsolete.encode() in (root / name).read_bytes()]
        self.assertEqual(matches, [])

    def test_only_release_has_contents_write(self):
        self.assertRegex(WORKFLOW, re.compile(r'^permissions:\n  contents: read\n', re.M))
        for name in re.findall(r'^  ([\w-]+):$', WORKFLOW, re.M):
            if name in ('push', 'workflow_dispatch', 'contents'):
                continue
            if name == 'release':
                self.assertIn('    permissions:\n      contents: write', job(name))
            else:
                self.assertNotIn('contents: write', job(name))

    def test_actions_have_full_commit_pins(self):
        refs = re.findall(r'uses: (\S+)', WORKFLOW)
        self.assertTrue(refs)
        for ref in refs:
            self.assertRegex(ref, r'@[0-9a-f]{40}$')


if __name__ == '__main__':
    unittest.main(verbosity=2)
