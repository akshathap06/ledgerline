output "cluster_name" {
  description = "EKS cluster name, for `aws eks update-kubeconfig`."
  value       = module.eks.cluster_name
}

output "postgres_endpoint" {
  description = "RDS endpoint, for the Helm value postgres.host."
  value       = aws_db_instance.postgres.address
}

output "postgres_secret_arn" {
  description = "Secrets Manager secret holding the database credentials."
  value       = aws_secretsmanager_secret.db.arn
}

output "kafka_bootstrap_brokers_tls" {
  description = "MSK bootstrap brokers, for the Helm value kafka.bootstrap."
  value       = aws_msk_cluster.kafka.bootstrap_brokers_tls
}

output "ecr_repositories" {
  description = "Image repositories for the four services."
  value       = { for k, r in aws_ecr_repository.service : k => r.repository_url }
}
