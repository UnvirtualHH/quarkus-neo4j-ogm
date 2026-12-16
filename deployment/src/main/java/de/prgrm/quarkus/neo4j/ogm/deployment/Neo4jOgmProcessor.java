package de.prgrm.quarkus.neo4j.ogm.deployment;

import de.prgrm.quarkus.neo4j.ogm.runtime.mapping.EntityMapperRegistry;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.ReactiveRelationVisitor;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.ReactiveRepositoryRegistry;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.RelationVisitor;
import de.prgrm.quarkus.neo4j.ogm.runtime.repository.RepositoryRegistry;
import de.prgrm.quarkus.neo4j.ogm.runtime.schema.IdConstraintInitializer;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.ReactiveTransactionManager;
import de.prgrm.quarkus.neo4j.ogm.runtime.tx.TransactionManager;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.IndexDependencyBuildItem;

class Neo4jOgmProcessor {

    private static final String FEATURE = "neo4j-ogm";

    @BuildStep
    FeatureBuildItem feature() {
        return new FeatureBuildItem(FEATURE);
    }

    /**
     * Makes {@code jakarta.transaction.Transactional} known to ArC as an interceptor binding also when no
     * JTA extension is present (the API jar is not part of the bean archive index otherwise), so that
     * {@code JtaTransactionalInterceptor} applies to it.
     */
    @BuildStep
    IndexDependencyBuildItem indexJtaTransactional() {
        return new IndexDependencyBuildItem("jakarta.transaction", "jakarta.transaction-api");
    }

    @BuildStep
    void registerBeans(BuildProducer<AdditionalBeanBuildItem> additionalBeans) {
        additionalBeans.produce(AdditionalBeanBuildItem.unremovableOf(RelationVisitor.class));
        additionalBeans.produce(AdditionalBeanBuildItem.unremovableOf(ReactiveRelationVisitor.class));
        additionalBeans.produce(AdditionalBeanBuildItem.unremovableOf(TransactionManager.class));
        additionalBeans.produce(AdditionalBeanBuildItem.unremovableOf(ReactiveTransactionManager.class));
        additionalBeans.produce(AdditionalBeanBuildItem.unremovableOf(EntityMapperRegistry.class));
        additionalBeans.produce(AdditionalBeanBuildItem.unremovableOf(IdConstraintInitializer.class));
        additionalBeans.produce(AdditionalBeanBuildItem.unremovableOf(RepositoryRegistry.class));
        additionalBeans.produce(AdditionalBeanBuildItem.unremovableOf(ReactiveRepositoryRegistry.class));
    }
}
