package app.security.persistence;

import app.dto.CreateUserDTO;
import app.entities.Question;
import app.entities.User_question;
import java.util.Set;
import java.util.HashSet;
import app.persistence.RoleDAO;
import app.persistence.User_roleDAO;
import app.security.entities.Role;
import app.security.entities.User;
import app.security.entities.User_role;
import app.service.APIReader;
import dk.bugelhartmann.UserDTO;
import io.javalin.validation.ValidationException;
import jakarta.persistence.EntityExistsException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EntityNotFoundException;
import lombok.AllArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@AllArgsConstructor
public class SecurityDAO {
    private EntityManagerFactory emf;
    private static final Logger log = LoggerFactory.getLogger(SecurityDAO.class);


    public User getVerifiedUser(String username, String password) {
        try (EntityManager em = emf.createEntityManager()) {

            User user = em.createQuery(
                            "SELECT p FROM User p WHERE p.username = :username",
                            User.class)
                    .setParameter("username", username)
                    .getResultStream()
                    .findFirst()
                    .orElse(null);

            if (user == null || !user.verifyPassword(password)) {
                return null;
            }

            return user;
        }
    }


    public User createUser(CreateUserDTO createUserDTO) {
        EntityManager em = emf.createEntityManager();

        try {
            em.getTransaction().begin();

            User user = new User(createUserDTO.getUsername(), createUserDTO.getPassword(), createUserDTO.getEmail());

            User existingUser = em.createQuery(
                            "SELECT u FROM User u WHERE u.username = :username",
                            User.class
                    )
                    .setParameter("username", createUserDTO.getUsername())
                    .getResultStream()
                    .findFirst()
                    .orElse(null);

            if (existingUser != null) {
                throw new EntityExistsException(
                        "User already exists"
                );
            }

            Role role = em.createQuery("SELECT r FROM Role r WHERE r.role = :role", Role.class
                    )
                    .setParameter("role", "anyone")
                    .getResultStream()
                    .findFirst()
                    .orElse(null);

            if (role == null) {
                role = new Role("anyone");
                em.persist(role);
            }
            em.persist(user);

            User_role userRole = new User_role(user, role);
            em.persist(userRole);

            user.addUser_role(userRole);

            em.getTransaction().commit();

            return user;

        } catch (RuntimeException e) {
            if (em.getTransaction().isActive()) {
                em.getTransaction().rollback();
            }
            throw e;

        } finally {
            em.close();
        }
    }

    public Role createRole(String roleName) {
        EntityManager em = emf.createEntityManager();

        try {
            em.getTransaction().begin();

            Role existingRole = em.createQuery(
                            "SELECT r FROM Role r WHERE r.role = :role",
                            Role.class
                    )
                    .setParameter("role", roleName)
                    .getResultStream()
                    .findFirst()
                    .orElse(null);

            if (existingRole != null) {
                throw new EntityExistsException(
                        "Role already exists: " + roleName
                );
            }

            Role newRole = new Role(roleName);
            em.persist(newRole);

            em.getTransaction().commit();

            return newRole;

        } catch (RuntimeException e) {
            if (em.getTransaction().isActive()) {
                em.getTransaction().rollback();
            }
            throw e;

        } finally {
            em.close();
        }
    }

    public User addUserRole(String username, String roleName) {
        EntityManager em = emf.createEntityManager();

        try {
            em.getTransaction().begin();

            User user = em.createQuery(
                            "SELECT u FROM User u WHERE u.username = :username",
                            User.class
                    )
                    .setParameter("username", username)
                    .getResultStream()
                    .findFirst()
                    .orElse(null);

            if (user == null) {
                throw new EntityNotFoundException(
                        "User not found: " + username
                );
            }

            Role role = em.createQuery(
                            "SELECT r FROM Role r WHERE r.role = :role",
                            Role.class
                    )
                    .setParameter("role", roleName)
                    .getResultStream()
                    .findFirst()
                    .orElseThrow(() -> new EntityNotFoundException(
                            "Role not found: " + roleName
                    ));

            // Avoid adding the same role twice
            boolean alreadyHasRole = user.getUser_roles().stream()
                    .anyMatch(ur ->
                            ur.getRole().getRole().equals(roleName)
                    );

            if (alreadyHasRole) {
                em.getTransaction().commit();
                return user;
            }

            User_role userRole = new User_role(user, role);

            em.persist(userRole);
            user.addUser_role(userRole);

            em.getTransaction().commit();

            return user;

        } catch (RuntimeException e) {
            if (em.getTransaction().isActive()) {
                em.getTransaction().rollback();
            }
            throw e;

        } finally {
            em.close();
        }
    }

    public User addRole(UserDTO userDTO, String newRole) {
        EntityManager em = emf.createEntityManager();

        try {
            em.getTransaction().begin();

            User existingUser = em.createQuery(
                            "SELECT u FROM User u WHERE u.username = :username",
                            User.class
                    )
                    .setParameter("username", userDTO.getUsername())
                    .getResultStream()
                    .findFirst()
                    .orElse(null);

            if (existingUser == null) {
                throw new EntityExistsException(
                        "User dosent exist"
                );
            }

            Role role = em.createQuery("SELECT r FROM Role r WHERE r.role = :role", Role.class
                    )
                    .setParameter("role", newRole)
                    .getResultStream()
                    .findFirst()
                    .orElse(null);

            if (role == null) {
                role = new Role(newRole);
                em.persist(role);
            }
            existingUser.addUser_role(new User_role(existingUser, role));
            //em.merge(user);
            em.getTransaction().commit();
            return existingUser;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // Merge rather than replace so an older browser cannot erase newer answers.
    public Set<Integer> syncProgress(String username, Set<Integer> incoming) {
        try (EntityManager em = emf.createEntityManager()) {
            em.getTransaction().begin();
            try {
                // Serialize concurrent updates for this account, including first answers.
                var users = em.createNativeQuery(
                        "SELECT user_id FROM a_user WHERE username = :name FOR UPDATE")
                    .setParameter("name", username)
                    .getResultList();
                if (users.size() != 1) throw new EntityNotFoundException();

                int userId = ((Number) users.get(0)).intValue();
                Set<Integer> saved = new HashSet<>(em.createQuery(
                        "SELECT uq.question.id FROM User_question uq " +
                        "WHERE uq.user.id = :uid AND uq.isAnswered = true", Integer.class)
                    .setParameter("uid", userId)
                    .getResultList());

                Set<Integer> missing = new HashSet<>(incoming);
                missing.removeAll(saved);
                if (!missing.isEmpty()) {
                    var existingIds = em.createQuery(
                            "SELECT q.id FROM Question q WHERE q.id IN :ids", Integer.class)
                        .setParameter("ids", missing)
                        .getResultList();
                    User user = em.getReference(User.class, userId);
                    for (int id : existingIds) {
                        int updated = em.createQuery(
                                "UPDATE User_question uq SET uq.isAnswered = true, uq.updatedAt = :now " +
                                "WHERE uq.user.id = :uid AND uq.question.id = :qid")
                            .setParameter("now", java.time.LocalDateTime.now())
                            .setParameter("uid", userId)
                            .setParameter("qid", id)
                            .executeUpdate();
                        if (updated == 0) {
                            em.persist(new User_question(user, em.getReference(Question.class, id), true));
                        }
                        saved.add(id);
                    }
                }
                em.getTransaction().commit();
                return saved;
            } catch (RuntimeException e) {
                if (em.getTransaction().isActive()) em.getTransaction().rollback();
                throw e;
            }
        }
    }
}
