// Jenkins 없이 실제 Jenkinsfile의 환경 설정과 reportResult를 실행합니다. 네트워크·배포는 호출하지 않습니다.
// 실행: groovy pipeline_report_test.groovy <gscode-pipeline.Jenkinsfile>
import groovy.json.JsonSlurperClassic

def loader = new GroovyClassLoader()
loader.parseClass('package org.jenkinsci.plugins.workflow.steps; class FlowInterruptedException extends RuntimeException {}')

def createPipeline = { String number, Map files ->
  def env = [WORKSPACE: '/workspace/app', BUILD_NUMBER: number, JOB_BASE_NAME: 'app', BUILD_URL: 'http://example.invalid/build']
  def binding = new Binding([
    params: [:], env: env, any: 'any',
    currentBuild: [currentResult: 'FAILURE', number: number.toInteger(), startTimeInMillis: System.currentTimeMillis()],
  ])
  def script = new GroovyShell(loader, binding).parse(new File(args[0]).getText('UTF-8'), 'GSCodePipeline.groovy')
  script.metaClass.pipeline = { Closure body -> body() }
  script.metaClass.agent = { Object ignored -> }
  script.metaClass.options = { Closure ignored -> }
  script.metaClass.environment = { Closure body ->
    body()
    ['CI_SCRIPTS', 'CI_APP_JOB', 'CI_BUILD_NAME', 'CI_STATE'].each { name -> env[name] = binding.getVariable(name).toString() }
  }
  script.metaClass.stages = { Closure ignored -> }
  script.metaClass.post = { Closure ignored -> }
  script.metaClass.echo = { String ignored -> }
  script.metaClass.archiveArtifacts = { Map ignored -> }
  script.metaClass.fileExists = { String path -> files.containsKey(path) }
  script.metaClass.readFile = { String path -> files[path] }
  def captured = [:]
  script.metaClass.writeFile = { Map value -> captured.text = value.text }
  script.run()
  [script: script, env: env, captured: captured]
}

def report = { context, List stages ->
  context.script.setProperty('stageResults', stages)
  context.script.reportResult()
  new JsonSlurperClassic().parseText(context.captured.text)
}

def files = [:]
def previous = createPipeline('1', files)
files["${previous.env.CI_STATE}/failures.jsonl".toString()] = '{"ruleId":"G-04","title":"previous failure","location":{"path":"old-file"}}'
def result = report(previous, [[name: 'Verify', status: 'FAILURE', durationMs: 1]])
assert !result.containsKey('policyRef')
assert result.failures[0].ruleId == 'G-04'

def current = createPipeline('2', files)
assert current.env.CI_STATE != previous.env.CI_STATE
result = report(current, [[name: 'Verify', status: 'FAILURE', durationMs: 1]])
assert result.failures[0].ruleId == null
assert result.failures[0].title == 'Verify 단계 실패'
assert !result.toString().contains('old-file')

files["${current.env.CI_STATE}/failures.jsonl".toString()] = ''
result = report(current, [[name: 'Verify', status: 'SUCCESS'], [name: 'Build', status: 'FAILURE']])
assert !result.containsKey('policyRef')
assert result.failures[0].title == 'Build 단계 실패'
assert result.stages*.name == ['Verify', 'Build', 'Lint', 'Test', 'Push Image', 'Security Scan']
assert result.warnings == [] && result.warningCount == 0

result = report(current, [[name: 'Verify', status: 'FAILURE']])
assert result.failures[0].title == 'Verify 단계 실패'

result = report(current, [[name: 'Build', status: 'ABORTED']])
assert result.failures[0].title == 'Build 단계 실패'

def allStages = ['Verify', 'Build', 'Lint', 'Test', 'Push Image', 'Security Scan'].collect { [name: it, status: 'SUCCESS'] }
result = report(current, allStages)
assert result.failures.isEmpty()

// 경고는 failures와 같은 모양으로 남기고, 100건까지만 담은 뒤 전체 건수를 warningCount에 남깁니다.
def warning = { int i -> groovy.json.JsonOutput.toJson([ruleId: 'G-08', title: "경고 $i", location: [path: 'frontend/src/a.ts', line: i], detail: "경고 $i", fixRequest: null, secretExposed: false]) }
files["${current.env.CI_STATE}/warnings.jsonl".toString()] = (1..130).collect(warning).join('\n')
result = report(current, allStages)
assert result.warningCount == 130
assert result.warnings.size() == 100
assert result.warnings[0].ruleId == 'G-08' && result.warnings[0].location.line == 1
assert result.failures.isEmpty()
println '통과: 규칙 버전 없음, 빌드별 상태 분리, 이전 실패 배제, 빈 결과·중단·성공 처리, 새 단계 목록, 경고 상한'
