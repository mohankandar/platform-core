package com.documentplatform.syslog.spring;

import com.documentplatform.monitoring.DependencyCheck;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotationMetadata;

/** One {@link DependencyCheck} bean per configured destination, named {@code syslogCheck.<destination>}. */
final class DestinationChecksRegistrar implements ImportBeanDefinitionRegistrar, EnvironmentAware, BeanFactoryAware {

    private Environment environment;
    private BeanFactory beans;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void setBeanFactory(BeanFactory beanFactory) {
        this.beans = beanFactory;
    }

    @Override
    public void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
        SyslogProperties p = Binder.get(environment).bind(SyslogProperties.PREFIX, SyslogProperties.class)
                .orElseGet(SyslogProperties::new);
        p.getDestinations().forEach((name, d) -> registry.registerBeanDefinition("syslogCheck." + name,
                BeanDefinitionBuilder.genericBeanDefinition(DependencyCheck.class,
                        () -> new DestinationCheck(name, d.isRequired(), beans)).getBeanDefinition()));
    }
}
