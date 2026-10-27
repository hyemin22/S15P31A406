#!/usr/bin/env bash
# 운영 AWS 계정의 자원 상태와 실제 비용을 읽기만 해서 보여 줍니다. 아무것도 바꾸지 않습니다.
# 계획(docs/wiki/04-team/budget.md)과 비교하는 일은 사람이나 aws-cost-check 스킬이 합니다.
# 저장소 루트의 Git Bash에서 실행합니다: bash infra/terraform/check-aws.sh
# Cost Explorer API는 요청 한 번에 0.01 USD가 붙습니다. 이 스크립트는 4번 부릅니다.
set -uo pipefail

export AWS_PROFILE=${AWS_PROFILE:-gscode}
export AWS_REGION=${AWS_REGION:-us-east-2}
CLUSTER=${CLUSTER:-gscode}
KUBE_CONTEXT=${KUBE_CONTEXT:-gscode-eks}

if ! command -v aws >/dev/null 2>&1 && command -v cygpath >/dev/null 2>&1; then
  export PATH="$PATH:$(cygpath "$LOCALAPPDATA")/Microsoft/WinGet/Links:/c/Program Files/Amazon/AWSCLIV2"
fi

warn() { printf '[주의] %s\n' "$*"; WARNED=1; }
ok() { printf '[정상] %s\n' "$*"; }
section() { printf '\n== %s\n' "$*"; }
WARNED=0

if ! ACCOUNT=$(aws sts get-caller-identity --query Account --output text 2>/dev/null); then
  echo "AWS 자격 증명($AWS_PROFILE)으로 로그인할 수 없습니다. 'aws configure --profile $AWS_PROFILE'를 확인합니다."; exit 1
fi
echo "계정 $ACCOUNT, 리전 $AWS_REGION, 프로필 $AWS_PROFILE"

# 1. 과금되는 자원
section "EKS 클러스터"
aws eks describe-cluster --name "$CLUSTER" --query 'cluster.[name,status,version]' --output text
LOG_TYPES=$(aws eks describe-cluster --name "$CLUSTER" --query 'cluster.logging.clusterLogging[?enabled].types[]' --output text)
if [ -n "$LOG_TYPES" ]; then warn "제어 평면 로그가 켜져 있습니다: $LOG_TYPES (CloudWatch 수집 요금)"; else ok "제어 평면 로그 꺼짐"; fi

section "노드 그룹 (이름, 인스턴스, min, desired, max, 상태)"
for ng in $(aws eks list-nodegroups --cluster-name "$CLUSTER" --query nodegroups --output text); do
  aws eks describe-nodegroup --cluster-name "$CLUSTER" --nodegroup-name "$ng" \
    --query 'nodegroup.[nodegroupName,instanceTypes[0],scalingConfig.minSize,scalingConfig.desiredSize,scalingConfig.maxSize,status]' --output text
done

section "EC2 인스턴스 (켜짐·멈춤)"
aws ec2 describe-instances --filters Name=instance-state-name,Values=pending,running,stopping,stopped \
  --query 'Reservations[].Instances[].[InstanceId,InstanceType,State.Name,LaunchTime]' --output text

section "EBS 볼륨"
aws ec2 describe-volumes --query 'Volumes[].[VolumeId,Size,VolumeType,State]' --output text
UNATTACHED=$(aws ec2 describe-volumes --filters Name=status,Values=available --query 'Volumes[].VolumeId' --output text)
if [ -n "$UNATTACHED" ]; then warn "어디에도 붙지 않은 볼륨: $UNATTACHED"; else ok "붙지 않은 볼륨 없음"; fi

section "RDS (이름, 클래스, Multi-AZ, GB, 저장소, 백업 일수, 상태)"
aws rds describe-db-instances \
  --query 'DBInstances[].[DBInstanceIdentifier,DBInstanceClass,MultiAZ,AllocatedStorage,StorageType,BackupRetentionPeriod,DBInstanceStatus]' --output text

section "NAT Gateway, 로드밸런서, 공인 IPv4"
aws ec2 describe-nat-gateways --filter Name=state,Values=available --query 'NatGateways[].[NatGatewayId,State]' --output text
aws elbv2 describe-load-balancers --query 'LoadBalancers[].[LoadBalancerName,Type,State.Code]' --output text
CLASSIC=$(aws elb describe-load-balancers --query 'LoadBalancerDescriptions[].LoadBalancerName' --output text)
[ -n "$CLASSIC" ] && warn "Classic Load Balancer가 있습니다: $CLASSIC"
aws ec2 describe-network-interfaces --query 'NetworkInterfaces[?Association.PublicIp].[Association.PublicIp,InterfaceType,Description]' --output text
FREE_EIP=$(aws ec2 describe-addresses --query 'Addresses[?AssociationId==`null`].PublicIp' --output text)
if [ -n "$FREE_EIP" ]; then warn "연결되지 않은 Elastic IP(그래도 과금): $FREE_EIP"; else ok "연결되지 않은 Elastic IP 없음"; fi

section "ECR 저장소 (이름, 이미지 수, MB)"
for r in $(aws ecr describe-repositories --query 'repositories[].repositoryName' --output text); do
  aws ecr describe-images --repository-name "$r" --output text \
    --query "['$r', length(imageDetails), sum(imageDetails[].imageSizeInBytes)]" | awk '{printf "%s %s %d\n", $1, $2, $3/1048576}'
done

section "S3 버킷, Route 53 호스팅 영역"
aws s3api list-buckets --query 'Buckets[].Name' --output text
aws route53 list-hosted-zones --query 'HostedZones[].Name' --output text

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

# 4. 실제 비용 (크레딧 빼기 전, Cost Explorer, 하루 늦게 반영)
NOT_CREDIT='{"Not":{"Dimensions":{"Key":"RECORD_TYPE","Values":["Credit"]}}}'
TODAY=$(date -u +%F)
MONTH_START=$(date -u +%Y-%m-01)
YESTERDAY=$(date -u -d '1 day ago' +%F)
LAST_FULL=$(date -u -d '2 days ago' +%F)

section "하루 비용 (최근 14일, USD, 어제·오늘은 덜 반영됨)"
DAILY=$(aws ce get-cost-and-usage --time-period Start="$(date -u -d '14 days ago' +%F)",End="$TODAY" --granularity DAILY \
  --metrics UnblendedCost --filter "$NOT_CREDIT" --query 'ResultsByTime[].[TimePeriod.Start,Total.UnblendedCost.Amount]' --output text)
echo "$DAILY" | awk '{printf "%s %8.2f\n", $1, $2}'
echo "$DAILY" | awk -v y="$YESTERDAY" '$1<y {d[++n]=$2} END {
  if (n<3) { print "완전한 날이 3일보다 적어 평균을 내지 않습니다."; exit }
  a=(d[n]+d[n-1]+d[n-2])/3; printf "최근 완전한 3일 평균 %.2f USD/일, 30.4일이면 월 %.2f USD\n", a, a*30.4 }'

section "서비스별 비용 ($LAST_FULL 하루, USD)"
aws ce get-cost-and-usage --time-period Start="$LAST_FULL",End="$YESTERDAY" --granularity DAILY --metrics UnblendedCost \
  --filter "$NOT_CREDIT" --group-by Type=DIMENSION,Key=SERVICE \
  --query 'ResultsByTime[0].Groups[].[Metrics.UnblendedCost.Amount,Keys[0]]' --output text \
  | awk -F'\t' '$1>0.005 {printf "%8.3f  %s\n", $1, $2}' | sort -rn

section "이번 달 서비스별 비용 ($MONTH_START ~ 오늘, USD)"
if [ "$MONTH_START" = "$TODAY" ]; then
  echo "오늘이 1일이라 이번 달 데이터가 아직 없습니다."
else
  aws ce get-cost-and-usage --time-period Start="$MONTH_START",End="$TODAY" --granularity MONTHLY --metrics UnblendedCost \
    --filter "$NOT_CREDIT" --group-by Type=DIMENSION,Key=SERVICE \
    --query 'ResultsByTime[0].Groups[].[Metrics.UnblendedCost.Amount,Keys[0]]' --output text \
    | awk -F'\t' '$1>0.001 {s+=$1; printf "%8.3f  %s\n", $1, $2} END {printf "%8.3f  합계\n", s}' | sort -rn
fi

section "적용된 크레딧 (최근 12개월 합계, USD)"
aws ce get-cost-and-usage --time-period Start="$(date -u -d "$MONTH_START -12 months" +%F)",End="$TODAY" --granularity MONTHLY \
  --metrics UnblendedCost --filter '{"Dimensions":{"Key":"RECORD_TYPE","Values":["Credit"]}}' \
  --query 'ResultsByTime[].Total.UnblendedCost.Amount' --output text | tr '\t' '\n' | awk '{s+=$1} END {printf "%.2f\n", -s}'

echo
if [ "$WARNED" = 1 ]; then echo "[주의] 항목을 확인합니다."; else echo "자원에 [주의] 항목이 없습니다."; fi
