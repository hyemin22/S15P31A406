#!/usr/bin/env bash
# 운영 AWS 계정의 자원 상태와 비용을 읽기만 해서 보여 줍니다. 아무것도 바꾸지 않습니다.
# 계획(docs/wiki/04-team/budget.md)과 비교하는 일은 사람이나 aws-cost-check 스킬이 합니다.
# 저장소 루트의 Git Bash에서 실행합니다.
#
#   bash infra/terraform/check-aws.sh        자원 점검 + 자원×단가 하루 요금 추정 (무료)
#   bash infra/terraform/check-aws.sh --ce   위에 더해 Cost Explorer 실제 비용·크레딧 (유료)
#
# Cost Explorer API는 요청 한 번에 0.01 USD가 붙습니다. --ce를 줄 때만 부르고, 보통 2번 부릅니다
# (결과가 길어 페이지가 나뉘면 페이지마다 1번씩 더). 부른 횟수는 끝에 출력합니다.
# 크레딧·부가세·이번 달 청구는 관리 계정 콘솔의 Bills CSV로 보는 것이 기본입니다(aws-cost-check 스킬).
set -uo pipefail

USE_CE=0
for arg in "$@"; do
  case "$arg" in
    --ce) USE_CE=1 ;;
    -h|--help) sed -n '2,11p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "알 수 없는 옵션: $arg (--ce, --help)"; exit 2 ;;
  esac
done

export AWS_PROFILE=${AWS_PROFILE:-gscode}
export AWS_REGION=${AWS_REGION:-us-east-2}
CLUSTER=${CLUSTER:-gscode}
KUBE_CONTEXT=${KUBE_CONTEXT:-gscode-eks}

if ! command -v aws >/dev/null 2>&1 && command -v cygpath >/dev/null 2>&1; then
  export PATH="$PATH:$(cygpath "$LOCALAPPDATA")/Microsoft/WinGet/Links:/c/Program Files/Amazon/AWSCLIV2"
fi

# 온디맨드 단가 (us-east-2, USD). 시간 요금은 /시간, 저장 요금은 /GB·월. 단가가 바뀌면 여기만 고칩니다.
EKS_HOURLY=0.10
NAT_HOURLY=0.045
LB_HOURLY=0.0225
IPV4_HOURLY=0.005
EBS_GP3_GB_MONTH=0.08
RDS_GP3_GB_MONTH=0.115
ECR_GB_MONTH=0.10
ROUTE53_ZONE_MONTH=0.50
declare -A EC2_HOURLY=([t4g.small]=0.0168 [t4g.medium]=0.0336 [t4g.large]=0.0672 [t4g.xlarge]=0.1344)
declare -A RDS_HOURLY=([db.t4g.micro]=0.016 [db.t4g.small]=0.032 [db.t4g.medium]=0.065 [db.t4g.large]=0.129)

warn() { printf '[주의] %s\n' "$*"; WARNED=1; }
ok() { printf '[정상] %s\n' "$*"; }
section() { printf '\n== %s\n' "$*"; }
WARNED=0

if ! ACCOUNT=$(aws sts get-caller-identity --query Account --output text 2>/dev/null); then
  echo "AWS 자격 증명($AWS_PROFILE)으로 로그인할 수 없습니다. 'aws configure --profile $AWS_PROFILE'를 확인합니다."; exit 1
fi
echo "계정 $ACCOUNT, 리전 $AWS_REGION, 프로필 $AWS_PROFILE"

# 1. 과금되는 자원 (하루 요금 추정에 쓸 개수도 모읍니다)
section "EKS 클러스터"
EKS_INFO=$(aws eks describe-cluster --name "$CLUSTER" --query 'cluster.[name,status,version]' --output text)
echo "$EKS_INFO"
EKS_COUNT=$(printf '%s\n' "$EKS_INFO" | awk '$2=="ACTIVE"' | wc -l)
LOG_TYPES=$(aws eks describe-cluster --name "$CLUSTER" --query 'cluster.logging.clusterLogging[?enabled].types[]' --output text)
if [ -n "$LOG_TYPES" ]; then warn "제어 평면 로그가 켜져 있습니다: $LOG_TYPES (CloudWatch 수집 요금)"; else ok "제어 평면 로그 꺼짐"; fi

section "노드 그룹 (이름, 인스턴스, min, desired, max, 상태)"
for ng in $(aws eks list-nodegroups --cluster-name "$CLUSTER" --query nodegroups --output text); do
  aws eks describe-nodegroup --cluster-name "$CLUSTER" --nodegroup-name "$ng" \
    --query 'nodegroup.[nodegroupName,instanceTypes[0],scalingConfig.minSize,scalingConfig.desiredSize,scalingConfig.maxSize,status]' --output text
done

section "EC2 인스턴스 (켜짐·멈춤)"
INSTANCES=$(aws ec2 describe-instances --filters Name=instance-state-name,Values=pending,running,stopping,stopped \
  --query 'Reservations[].Instances[].[InstanceId,InstanceType,State.Name,LaunchTime]' --output text)
[ -n "$INSTANCES" ] && echo "$INSTANCES"

section "EBS 볼륨"
VOLUMES=$(aws ec2 describe-volumes --query 'Volumes[].[VolumeId,Size,VolumeType,State]' --output text)
[ -n "$VOLUMES" ] && echo "$VOLUMES"
UNATTACHED=$(aws ec2 describe-volumes --filters Name=status,Values=available --query 'Volumes[].VolumeId' --output text)
if [ -n "$UNATTACHED" ]; then warn "어디에도 붙지 않은 볼륨: $UNATTACHED"; else ok "붙지 않은 볼륨 없음"; fi

section "RDS (이름, 클래스, Multi-AZ, GB, 저장소, 백업 일수, 상태)"
RDS_LIST=$(aws rds describe-db-instances \
  --query 'DBInstances[].[DBInstanceIdentifier,DBInstanceClass,MultiAZ,AllocatedStorage,StorageType,BackupRetentionPeriod,DBInstanceStatus]' --output text)
[ -n "$RDS_LIST" ] && echo "$RDS_LIST"

section "NAT Gateway, 로드밸런서, 공인 IPv4"
NATS=$(aws ec2 describe-nat-gateways --filter Name=state,Values=available --query 'NatGateways[].[NatGatewayId,State]' --output text)
[ -n "$NATS" ] && echo "$NATS"
LBS=$(aws elbv2 describe-load-balancers --query 'LoadBalancers[].[LoadBalancerName,Type,State.Code]' --output text)
[ -n "$LBS" ] && echo "$LBS"
CLASSIC=$(aws elb describe-load-balancers --query 'LoadBalancerDescriptions[].LoadBalancerName' --output text)
[ -n "$CLASSIC" ] && warn "Classic Load Balancer가 있습니다: $CLASSIC"
PUBLIC_IPS=$(aws ec2 describe-network-interfaces --query 'NetworkInterfaces[?Association.PublicIp].[Association.PublicIp,InterfaceType,Description]' --output text)
[ -n "$PUBLIC_IPS" ] && echo "$PUBLIC_IPS"
FREE_EIP=$(aws ec2 describe-addresses --query 'Addresses[?AssociationId==`null`].PublicIp' --output text)
if [ -n "$FREE_EIP" ]; then warn "연결되지 않은 Elastic IP(그래도 과금): $FREE_EIP"; else ok "연결되지 않은 Elastic IP 없음"; fi

section "ECR 저장소 (이름, 이미지 수, MB)"
ECR_LIST=$(for r in $(aws ecr describe-repositories --query 'repositories[].repositoryName' --output text); do
  aws ecr describe-images --repository-name "$r" --output text \
    --query "['$r', length(imageDetails), sum(imageDetails[].imageSizeInBytes)]" | awk '{printf "%s %s %d\n", $1, $2, $3/1048576}'
done)
[ -n "$ECR_LIST" ] && echo "$ECR_LIST"

section "S3 버킷, Route 53 호스팅 영역"
aws s3api list-buckets --query 'Buckets[].Name' --output text
ZONES=$(aws route53 list-hosted-zones --query 'HostedZones[].Name' --output text)
echo "$ZONES"

# 2. 없애기로 한 자원이 다시 생겼는지
section "남은 자원"
SECRETS=$(aws secretsmanager list-secrets --query 'SecretList[].Name' --output text)
if [ -n "$SECRETS" ]; then warn "Secrets Manager 비밀값(개당 월 0.40 USD): $SECRETS"; else ok "Secrets Manager 비밀값 없음"; fi
while read -r id _ state deletion; do
  if [ "$state" = PendingDeletion ]; then ok "고객 관리 KMS 키 $id 삭제 대기($deletion), 과금 안 됨"; else warn "고객 관리 KMS 키 $id ($state, 월 1 USD)"; fi
done < <(for k in $(aws kms list-keys --query 'Keys[].KeyId' --output text); do
  aws kms describe-key --key-id "$k" --query 'KeyMetadata.[KeyId,KeyManager,KeyState,DeletionDate]' --output text
done | awk '$2=="CUSTOMER"')
LOGS=$(aws logs describe-log-groups --query 'logGroups[].[logGroupName,storedBytes,retentionInDays]' --output text)
if [ -n "$LOGS" ]; then warn "CloudWatch 로그 그룹이 있습니다(이름, 바이트, 보관 일수):"; echo "$LOGS"; else ok "CloudWatch 로그 그룹 없음"; fi

# 3. 클러스터 안 (EKS API가 내 IP를 허용할 때만)
section "Kubernetes ($KUBE_CONTEXT)"
if kubectl --context "$KUBE_CONTEXT" get nodes --request-timeout=10s 2>/dev/null; then
  kubectl --context "$KUBE_CONTEXT" -n kube-system get deploy cluster-autoscaler-aws-cluster-autoscaler --no-headers 2>/dev/null \
    | awk '{print "Cluster Autoscaler " $2}'
  NOT_READY=$(kubectl --context "$KUBE_CONTEXT" get deploy -A --no-headers 2>/dev/null | awk '{split($3,a,"/"); if (a[1]!=a[2]) print $1"/"$2" "$3}')
  if [ -n "$NOT_READY" ]; then warn "준비되지 않은 Deployment:"; echo "$NOT_READY"; else ok "모든 Deployment 준비됨"; fi
else
  warn "클러스터에 연결할 수 없습니다. 내 IP가 EKS API 허용 목록에 있는지 봅니다(aws-infra-setup.md 14절)."
fi

# 4. 하루 요금 추정 (위에서 센 자원 × 단가, Cost Explorer를 부르지 않음)
section "하루 요금 추정 (자원 × 단가, USD, Cost Explorer 안 씀)"
day() { awk -v h="$1" 'BEGIN {printf "%.4f", h*24}'; }   # 시간 단가 → 하루
gbday() { awk -v gb="$1" -v p="$2" 'BEGIN {printf "%.4f", gb*p/30.4}'; }   # GB·월 단가 → 하루
ESTIMATE_LINES=""
add() { ESTIMATE_LINES+="$1"$'\t'"$2"$'\n'; }   # 금액, 설명

add "$(awk -v n="$EKS_COUNT" -v d="$(day $EKS_HOURLY)" 'BEGIN {printf "%.4f", n*d}')" "EKS 클러스터 ${EKS_COUNT}개"

RUNNING=$(printf '%s\n' "$INSTANCES" | awk '$3=="running" {print $2}' | sort | uniq -c)
while read -r n type; do
  [ -z "${type:-}" ] && continue
  if [ -n "${EC2_HOURLY[$type]:-}" ]; then
    add "$(awk -v n="$n" -v d="$(day "${EC2_HOURLY[$type]}")" 'BEGIN {printf "%.4f", n*d}')" "EC2 $type ${n}대"
  else
    warn "EC2 $type 단가가 스크립트에 없어 추정에서 뺐습니다(${n}대)."
  fi
done <<< "$RUNNING"

GP3_GB=$(printf '%s\n' "$VOLUMES" | awk '$3=="gp3" {s+=$2} END {print s+0}')
OTHER_VOL=$(printf '%s\n' "$VOLUMES" | awk 'NF && $3!="gp3" {print $1"("$3")"}' | tr '\n' ' ')
add "$(gbday "$GP3_GB" $EBS_GP3_GB_MONTH)" "EBS gp3 ${GP3_GB}GB"
[ -n "$OTHER_VOL" ] && warn "gp3가 아닌 볼륨은 추정에서 뺐습니다: $OTHER_VOL"

while read -r name class multi gb storage _ _; do
  [ -z "${class:-}" ] && continue
  az=1; [ "$multi" = True ] && az=2
  if [ -n "${RDS_HOURLY[$class]:-}" ]; then
    add "$(awk -v a="$az" -v d="$(day "${RDS_HOURLY[$class]}")" 'BEGIN {printf "%.4f", a*d}')" "RDS $name $class (AZ ${az}개)"
  else
    warn "RDS $class 단가가 스크립트에 없어 추정에서 뺐습니다."
  fi
  [ "$storage" = gp3 ] || warn "RDS 저장소 $storage는 gp3 단가로 계산했습니다."
  add "$(awk -v a="$az" -v d="$(gbday "$gb" $RDS_GP3_GB_MONTH)" 'BEGIN {printf "%.4f", a*d}')" "RDS $name 저장소 ${gb}GB"
done <<< "$RDS_LIST"

NAT_COUNT=$(printf '%s\n' "$NATS" | awk 'NF' | wc -l)
LB_COUNT=$(printf '%s\n' "$LBS" | awk 'NF' | wc -l)
IPV4_COUNT=$(( $(printf '%s\n' "$PUBLIC_IPS" | awk 'NF' | wc -l) + $(printf '%s\n' "$FREE_EIP" | tr '\t' '\n' | awk 'NF' | wc -l) ))
add "$(awk -v n="$NAT_COUNT" -v d="$(day $NAT_HOURLY)" 'BEGIN {printf "%.4f", n*d}')" "NAT Gateway ${NAT_COUNT}개 (시간 요금만)"
add "$(awk -v n="$LB_COUNT" -v d="$(day $LB_HOURLY)" 'BEGIN {printf "%.4f", n*d}')" "로드밸런서 ${LB_COUNT}개 (시간 요금만)"
add "$(awk -v n="$IPV4_COUNT" -v d="$(day $IPV4_HOURLY)" 'BEGIN {printf "%.4f", n*d}')" "공인 IPv4 ${IPV4_COUNT}개"

ECR_GB=$(printf '%s\n' "$ECR_LIST" | awk 'NF {s+=$3} END {printf "%.1f", s/1024}')
add "$(gbday "$ECR_GB" $ECR_GB_MONTH)" "ECR ${ECR_GB}GB"

ZONE_COUNT=$(printf '%s\n' "$ZONES" | tr '\t' '\n' | awk 'NF' | wc -l)
printf '%s' "$ESTIMATE_LINES" | awk -F'\t' '{printf "%8.2f  %s\n", $1, $2}'
printf '%s' "$ESTIMATE_LINES" | awk -F'\t' -v z="$ZONE_COUNT" -v zp="$ROUTE53_ZONE_MONTH" '{s+=$1} END {
  printf "%8.2f  합계/일\n", s
  printf "월 환산 %.2f USD (하루 × 30.4 + Route 53 호스팅 영역 %d개 %.2f, 부가세 제외)\n", s*30.4 + z*zp, z, z*zp }'
echo "빠진 것: NAT 처리·데이터 전송, ALB 처리 용량(LCU), S3, Athena, Cost Explorer 조회, 크레딧, 부가세."
echo "실제 하루 요금은 보통 이 추정보다 0.1 USD 안팎 많습니다(2026-11-06 기준). 실제 청구는 Bills CSV나 --ce로 봅니다."

# 5. 실제 비용 (Cost Explorer, --ce일 때만. 하루 늦게 반영)
CE_CALLS=0
# 결과를 "날짜<TAB>유형|서비스|금액;유형|서비스|금액..." 줄로 받습니다. 첫 줄은 다음 페이지 토큰입니다.
CE_QUERY='[[NextPageToken || `"NONE"`], ResultsByTime[].[TimePeriod.Start, join(`";"`, Groups[].join(`"|"`, [Keys[0], Keys[1], Metrics.UnblendedCost.Amount]))]][]'
ce_grouped() {   # $1 시작일, $2 끝일(포함 안 함), $3 DAILY|MONTHLY. 결과는 CE_OUT에 담습니다(호출 수를 세려고 서브셸을 쓰지 않음).
  local token="" page
  CE_OUT=""
  for _ in 1 2 3 4 5; do
    page=$(aws ce get-cost-and-usage --time-period Start="$1",End="$2" --granularity "$3" --metrics UnblendedCost \
      --group-by Type=DIMENSION,Key=RECORD_TYPE Type=DIMENSION,Key=SERVICE \
      ${token:+--next-page-token "$token"} --query "$CE_QUERY" --output text) || { warn "Cost Explorer 조회에 실패했습니다."; return 1; }
    CE_CALLS=$((CE_CALLS+1))
    token=$(printf '%s\n' "$page" | head -1)
    CE_OUT+=$(printf '%s\n' "$page" | tail -n +2)$'\n'
    [ "$token" = NONE ] && break
  done
  [ "$token" = NONE ] || warn "Cost Explorer 결과가 5페이지를 넘어 뒷부분을 읽지 않았습니다."
}
# 위 줄을 "날짜<TAB>유형<TAB>서비스<TAB>금액" 한 줄씩으로 풉니다.
explode() { awk -F'\t' 'NF>=2 {n=split($2, g, ";"); for (i=1;i<=n;i++) {split(g[i], f, "|"); if (f[3]!="") printf "%s\t%s\t%s\t%s\n", $1, f[1], f[2], f[3]}}'; }

if [ "$USE_CE" = 1 ]; then
  TODAY=$(date -u +%F)
  MONTH_START=$(date -u +%Y-%m-01)
  YESTERDAY=$(date -u -d '1 day ago' +%F)
  LAST_FULL=$(date -u -d '2 days ago' +%F)

  ce_grouped "$(date -u -d '14 days ago' +%F)" "$TODAY" DAILY; DAILY=$(printf '%s' "$CE_OUT" | explode)
  ce_grouped "$(date -u -d "$MONTH_START -12 months" +%F)" "$TODAY" MONTHLY; MONTHLY=$(printf '%s' "$CE_OUT" | explode)

  section "하루 비용 (최근 14일, USD, 어제·오늘은 덜 반영됨)"
  echo "날짜          사용     크레딧   (사용에서 Route 53·Cost Explorer 조회를 뺀 값)"
  printf '%s\n' "$DAILY" | awk -F'\t' '
    $2=="Usage" {u[$1]+=$4; if ($3!="Amazon Route 53" && $3!="AWS Cost Explorer") c[$1]+=$4}
    $2=="Credit" {cr[$1]+=$4}
    NF {d[$1]=1}
    END {for (k in d) printf "%s %8.2f %8.2f   (%.2f)\n", k, u[k], cr[k], c[k]}' | sort
  printf '%s\n' "$DAILY" | awk -F'\t' -v y="$YESTERDAY" '
    $2=="Usage" && $1<y && $3!="Amazon Route 53" && $3!="AWS Cost Explorer" {c[$1]+=$4}
    END {for (k in c) printf "%s %s\n", k, c[k]}' | sort | tail -3 | awk '{d[++n]=$1; s+=$2} END {
      if (n<3) {print "완전한 날이 3일보다 적어 평균을 내지 않습니다."; exit}
      printf "최근 완전한 3일(%s~%s) 평균 %.2f USD/일(Route 53·조회 요금 제외), 30.4일이면 월 %.2f USD\n", d[1], d[3], s/3, s/3*30.4}'

  section "서비스별 비용 ($LAST_FULL 하루, 크레딧 차감 전, USD)"
  printf '%s\n' "$DAILY" | awk -F'\t' -v d="$LAST_FULL" '$1==d && $2=="Usage" && $4>0.005 {printf "%8.3f  %s\n", $4, $3}' | sort -rn

  section "이번 달 ($MONTH_START ~ 오늘, USD)"
  printf '%s\n' "$MONTHLY" | awk -F'\t' -v m="$MONTH_START" '
    $1==m {t[$2]+=$4}
    END {printf "사용 %.2f, 크레딧 %.2f, 부가세 %.2f → 청구(추정) %.2f\n",
      t["Usage"], t["Credit"], t["Tax"], t["Usage"]+t["Credit"]+t["Tax"]}'
  echo "  사용   크레딧  서비스"
  printf '%s\n' "$MONTHLY" | awk -F'\t' -v m="$MONTH_START" '
    $1==m && $2=="Usage" {u[$3]+=$4} $1==m && $2=="Credit" {c[$3]+=$4}
    END {for (s in u) if (u[s]>0.001 || c[s]<-0.001) printf "%8.3f %8.3f  %s\n", u[s], c[s], s}' | sort -rn
  OTHER_TYPES=$(printf '%s\n' "$MONTHLY" | awk -F'\t' 'NF && $2!="Usage" && $2!="Credit" && $2!="Tax" {print $2}' | sort -u | tr '\n' ' ')
  [ -n "$OTHER_TYPES" ] && warn "사용·크레딧·부가세가 아닌 기록이 있습니다: $OTHER_TYPES"

  section "적용된 크레딧 (최근 12개월 합계, USD)"
  printf '%s\n' "$MONTHLY" | awk -F'\t' '$2=="Credit" {s+=$4} END {printf "%.2f\n", -s}'

  echo
  echo "Cost Explorer를 ${CE_CALLS}번 불렀습니다($(awk -v n="$CE_CALLS" 'BEGIN {printf "%.2f", n*0.01}') USD)."
else
  echo
  echo "Cost Explorer는 부르지 않았습니다. 실제 비용·크레딧은 관리 계정의 Bills CSV로 보거나, 필요하면 --ce로 다시 실행합니다(보통 2번, 0.02 USD)."
fi

echo
if [ "$WARNED" = 1 ]; then echo "[주의] 항목을 확인합니다."; else echo "자원에 [주의] 항목이 없습니다."; fi
