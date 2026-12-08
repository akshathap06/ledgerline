# Ledgerline on AWS: the shape a production deployment would take.
#
# This configuration is validated in CI (fmt, init, validate) but deliberately never applied by
# this repository: every service here costs money while it runs. Local development and CI use
# Docker Compose and k3d instead.
#
#   VPC (3 AZs, private subnets for workloads and data)
#   ├── EKS: the four Ledgerline services, deployed with the Helm chart in deploy/helm
#   ├── RDS PostgreSQL 17, Multi-AZ, logical replication on (for Debezium)
#   ├── MSK (Kafka) across 3 AZs, TLS in transit
#   └── ECR repositories for the service images

locals {
  name     = "ledgerline-${var.environment}"
  azs      = slice(data.aws_availability_zones.available.names, 0, 3)
  services = ["ledger-service", "fx-service", "payments-service", "reconciler"]
}

data "aws_availability_zones" "available" {
  state = "available"
}

module "vpc" {
  source  = "terraform-aws-modules/vpc/aws"
  version = "~> 5.16"

  name = local.name
  cidr = var.vpc_cidr
  azs  = local.azs

  private_subnets  = [for i, _ in local.azs : cidrsubnet(var.vpc_cidr, 4, i)]
  public_subnets   = [for i, _ in local.azs : cidrsubnet(var.vpc_cidr, 8, 48 + i)]
  database_subnets = [for i, _ in local.azs : cidrsubnet(var.vpc_cidr, 8, 64 + i)]

  enable_nat_gateway     = true
  single_nat_gateway     = false
  one_nat_gateway_per_az = true

  create_database_subnet_group = true

  public_subnet_tags  = { "kubernetes.io/role/elb" = 1 }
  private_subnet_tags = { "kubernetes.io/role/internal-elb" = 1 }
}

module "eks" {
  source  = "terraform-aws-modules/eks/aws"
  version = "~> 20.31"

  cluster_name    = local.name
  cluster_version = var.kubernetes_version

  vpc_id     = module.vpc.vpc_id
  subnet_ids = module.vpc.private_subnets

  cluster_endpoint_public_access           = true
  enable_cluster_creator_admin_permissions = true

  cluster_addons = {
    coredns                = {}
    kube-proxy             = {}
    vpc-cni                = {}
    eks-pod-identity-agent = {}
    metrics-server         = {}
  }

  eks_managed_node_groups = {
    services = {
      ami_type       = "AL2023_ARM_64_STANDARD"
      instance_types = var.node_instance_types
      min_size       = 3
      max_size       = 9
      desired_size   = 3
    }
  }
}

resource "aws_ecr_repository" "service" {
  for_each = toset(local.services)

  name                 = "ledgerline/${each.key}"
  image_tag_mutability = "IMMUTABLE"

  image_scanning_configuration {
    scan_on_push = true
  }
}
