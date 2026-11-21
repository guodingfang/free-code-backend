package com.free.knowledge.repository;

import com.free.knowledge.model.document.ComponentObservationDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface ComponentObservationRepository extends MongoRepository<ComponentObservationDoc, String> {

    List<ComponentObservationDoc> findByComponentType(String componentType);

    ComponentObservationDoc findByComponentTypeAndPropPath(String componentType, String propPath);

    List<ComponentObservationDoc> findTop500ByOrderBySampleCountDesc();
}
